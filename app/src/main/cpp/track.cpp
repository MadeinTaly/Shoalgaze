// Inseguimento sulla NPU Rockchip (RKNN). Due reti: VitTrack (template 128x128 + ricerca 256x256,
// ~26 ms) segue il soggetto a ogni frame; il rilevatore di pesci (YOLO 320x320 int8, ~32 ms) ne da' la sagoma.
// Lavora su una copia del frame (nativeTrackGrab), cosi' i ritagli non tengono fermo lo streaming.
// librknnrt.so si carica con dlopen: senza NPU l'app parte lo stesso, solo senza inseguimento.
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <math.h>
#include <string.h>
#include <algorithm>
#include <atomic>
#include <thread>
#include <vector>
#include "rknn_api.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "Tracker", __VA_ARGS__)

long uvccam_copy_frame(std::vector<uint8_t> &dst, int *w, int *h, long want);   // uvccam.cpp

static const int TN = 128, SN = 256, GRID = 16, SLOTS = 2, FN = 320;
static std::vector<uint8_t> g_snap;
static int g_sw = 0, g_sh = 0;
static uint8_t g_tmpl[SLOTS][TN * TN * 3];
static uint8_t g_search[SN * SN * 3];
static uint8_t g_fin[2][FN * FN * 3];
static rknn_context g_rk = 0, g_fish = 0, g_fish2 = 0;   // il secondo condivide i pesi col primo
static decltype(&rknn_init) p_init;
static decltype(&rknn_inputs_set) p_set;
static decltype(&rknn_run) p_run;
static decltype(&rknn_outputs_get) p_get;
static decltype(&rknn_outputs_release) p_rel;

static inline uint8_t u8(int v) { return v < 0 ? 0 : v > 255 ? 255 : (uint8_t) v; }

// Quadrato di lato 'side' centrato in (cx,cy) -> RGB n x n. Fuori dal frame = nero, come in training.
// Pesi a 8 bit e colonne calcolate una volta: la CPU non deve far aspettare la NPU.
static void crop(float cx, float cy, float side, int n, uint8_t *out) {
    const float k = side / n, x0 = cx - side / 2, y0 = cy - side / 2;
    const int stride = g_sw * 2;
    struct Col { int y, c, a; };   // byte di luma e croma nella riga, peso del pixel a destra; y < 0 = fuori
    Col col[FN];
    for (int i = 0; i < n; i++) {
        const float fx = x0 + i * k; const int x = (int) floorf(fx);
        col[i] = { x < 0 || x >= g_sw - 1 ? -1 : x * 2, (x & ~1) * 2, (int) ((fx - x) * 256) };
    }
    for (int j = 0; j < n; j++) {
        const float fy = y0 + j * k; const int y = (int) floorf(fy), b = (int) ((fy - y) * 256);
        if (y < 0 || y >= g_sh - 1) { memset(out, 0, n * 3); out += n * 3; continue; }
        const uint8_t *r = g_snap.data() + y * stride, *q = r + stride;
        for (int i = 0; i < n; i++, out += 3) {
            const Col &m = col[i];
            if (m.y < 0) { out[0] = out[1] = out[2] = 0; continue; }
            const int top = r[m.y] * (256 - m.a) + r[m.y + 2] * m.a, low = q[m.y] * (256 - m.a) + q[m.y + 2] * m.a;
            const int l = 298 * (((top * (256 - b) + low * b) >> 8) - 16 * 256);   // 16 bit di frazione
            const int u = (r[m.c + 1] - 128) << 8, v = (r[m.c + 3] - 128) << 8;     // Y0 U Y1 V
            out[0] = u8((l + 409 * v) >> 16);
            out[1] = u8((l - 100 * u - 208 * v) >> 16);
            out[2] = u8((l + 516 * u) >> 16);
        }
    }
}

struct Fish { float s, x, y, w, h, c; };

// Pesci nel quadrato (cx,cy,side) del frame congelato, in px, dal piu' sicuro. Scarta quelli tagliati dal bordo del
// ritaglio: la sagoma non sarebbe intera. 'pix' = memoria per il ritaglio. Ritorna 0 o l'errore della NPU.
static int detect(rknn_context ctx, uint8_t *pix, float cx, float cy, float side, float minScore, std::vector<Fish> &keep) {
    keep.clear();
    crop(cx, cy, side, FN, pix);
    rknn_input in; memset(&in, 0, sizeof in);
    in.type = RKNN_TENSOR_UINT8; in.fmt = RKNN_TENSOR_NHWC; in.buf = pix; in.size = FN * FN * 3;
    rknn_output o[2]; memset(o, 0, sizeof o);   // coordinate (4 x N), punteggi (specie x N)
    for (int i = 0; i < 2; i++) { o[i].index = i; o[i].want_float = 1; }
    int r = p_set(ctx, 1, &in);
    if (!r) r = p_run(ctx, nullptr);
    if (!r) r = p_get(ctx, 2, o, nullptr);
    if (r) return r < 0 ? r : -2;
    static const int ANCH = 2100;                    // (40^2 + 20^2 + 10^2) a 320 px
    const int species = (int) (o[1].size / sizeof(float) / ANCH);
    const float *p = (float *) o[0].buf, *q = (float *) o[1].buf, k = side / FN, x0 = cx - side / 2, y0 = cy - side / 2, e = FN * 0.015f;
    std::vector<Fish> d;
    for (int i = 0; i < ANCH; i++) {
        float s = 0; int best = 0;
        for (int c = 0; c < species; c++) if (q[c * ANCH + i] > s) { s = q[c * ANCH + i]; best = c; }
        if (s < minScore) continue;
        const float x = p[i], y = p[ANCH + i], w = p[2 * ANCH + i], h = p[3 * ANCH + i];
        if ((x - w / 2 < e && x0 > 0) || (y - h / 2 < e && y0 > 0) ||
            (x + w / 2 > FN - e && x0 + side < g_sw) || (y + h / 2 > FN - e && y0 + side < g_sh)) continue;
        d.push_back({s, x0 + x * k, y0 + y * k, w * k, h * k, (float) best});
    }
    p_rel(ctx, 2, o);
    std::sort(d.begin(), d.end(), [](const Fish &a, const Fish &b) { return a.s > b.s; });
    for (const Fish &a : d) {
        bool dup = false;
        for (const Fish &b : keep) {
            const float iw = std::min(a.x + a.w / 2, b.x + b.w / 2) - std::max(a.x - a.w / 2, b.x - b.w / 2);
            const float ih = std::min(a.y + a.h / 2, b.y + b.h / 2) - std::max(a.y - a.h / 2, b.y - b.h / 2);
            const float inter = std::max(0.f, iw) * std::max(0.f, ih);
            if (inter > 0.5f * (a.w * a.h + b.w * b.h - inter)) { dup = true; break; }
        }
        if (!dup) keep.push_back(a);
    }
    return 0;
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_h96_hwstream_UvcNative_nativeTrackLoad(JNIEnv *env, jobject, jbyteArray model, jboolean fish) {
    rknn_context *ctx = fish ? &g_fish : &g_rk;
    if (*ctx) return 0;
    void *so = dlopen("librknnrt.so", RTLD_NOW);
    if (!so) { LOGI("NPU assente: %s", dlerror()); return -100; }
    p_init = (decltype(p_init)) dlsym(so, "rknn_init");
    p_set = (decltype(p_set)) dlsym(so, "rknn_inputs_set");
    p_run = (decltype(p_run)) dlsym(so, "rknn_run");
    p_get = (decltype(p_get)) dlsym(so, "rknn_outputs_get");
    p_rel = (decltype(p_rel)) dlsym(so, "rknn_outputs_release");
    if (!p_init || !p_set || !p_run || !p_get || !p_rel) return -101;
    jsize n = env->GetArrayLength(model);
    std::vector<uint8_t> m(n);
    env->GetByteArrayRegion(model, 0, n, (jbyte *) m.data());
    int r = p_init(ctx, m.data(), (uint32_t) n, 0, nullptr);
    if (r) *ctx = 0;
    else if (fish) {
        auto dup = (decltype(&rknn_dup_context)) dlsym(so, "rknn_dup_context");
        if (!dup || dup(&g_fish, &g_fish2)) g_fish2 = 0;   // resta un contesto solo: piu' lento, stesso risultato
        LOGI("secondo contesto: %s", g_fish2 ? "si'" : "no");
    }
    LOGI("rknn_init %s -> %d", fish ? "pesci" : "vit", r);
    return r;
}

// Congela un frame: il primo conservato da 'want' in poi, o l'ultimo (want < 0).
// Ritorna seq<<32 | larghezza<<16 | altezza, -1 se non c'e'.
JNIEXPORT jlong JNICALL
Java_com_h96_hwstream_UvcNative_nativeTrackGrab(JNIEnv *, jobject, jlong want) {
    const long seq = uvccam_copy_frame(g_snap, &g_sw, &g_sh, (long) want);
    if (seq < 0) return -1;
    return ((jlong) seq << 32) | (g_sw << 16) | g_sh;
}

JNIEXPORT void JNICALL
Java_com_h96_hwstream_UvcNative_nativeTrackTemplate(JNIEnv *, jobject, jint slot, jfloat cx, jfloat cy, jfloat side) {
    if (slot >= 0 && slot < SLOTS && g_sw > 0) crop(cx, cy, side, TN, g_tmpl[slot]);
}

// Cerca il template nel quadrato (cx,cy,side) del frame congelato. out = {score, cx, cy, w, h} in px.
JNIEXPORT jint JNICALL
Java_com_h96_hwstream_UvcNative_nativeTrackRun(JNIEnv *env, jobject, jint slot, jfloat cx, jfloat cy, jfloat side, jfloat focus, jfloatArray out) {
    if (!g_rk || g_sw <= 0 || slot < 0 || slot >= SLOTS) return -1;
    crop(cx, cy, side, SN, g_search);
    rknn_input in[2]; memset(in, 0, sizeof in);
    for (int i = 0; i < 2; i++) {
        in[i].index = i; in[i].type = RKNN_TENSOR_UINT8; in[i].fmt = RKNN_TENSOR_NHWC;
        in[i].buf = i ? g_search : g_tmpl[slot];
        in[i].size = i ? sizeof g_search : sizeof g_tmpl[slot];
    }
    rknn_output o[3]; memset(o, 0, sizeof o);
    for (int i = 0; i < 3; i++) { o[i].index = i; o[i].want_float = 1; }
    int r = p_set(g_rk, 2, in);
    if (!r) r = p_run(g_rk, nullptr);
    if (!r) r = p_get(g_rk, 3, o, nullptr);
    if (r) return r;
    const float *conf = (float *) o[0].buf, *wh = (float *) o[1].buf, *off = (float *) o[2].buf;
    // finestra di Hann: a parita' di somiglianza vince chi e' piu' vicino alla posizione attesa. A soggetto
    // perso si appiattisce (focus basso, come il long-term di pysot): puo' ricomparire ovunque nel ritaglio
    int best = 0; float bv = -1;
    for (int i = 0; i < GRID * GRID; i++) {
        const float a = 0.5f - 0.5f * cosf(2 * (float) M_PI * (i % GRID + 1) / (GRID + 1));
        const float b = 0.5f - 0.5f * cosf(2 * (float) M_PI * (i / GRID + 1) / (GRID + 1));
        const float k = conf[i] * (1 - focus + focus * a * b);
        if (k > bv) { bv = k; best = i; }
    }
    const int N = GRID * GRID;
    float v[5] = { conf[best],
                   cx - side / 2 + (best % GRID + off[best]) / GRID * side,
                   cy - side / 2 + (best / GRID + off[N + best]) / GRID * side,
                   wh[best] * side, wh[N + best] * side };
    p_rel(g_rk, 3, o);
    env->SetFloatArrayRegion(out, 0, 5, v);
    return 0;
}

// Pesci nel quadrato (cx,cy,side) del frame congelato. out = {score, cx, cy, w, h, tipo} in px per ognuno, dal piu' sicuro.
JNIEXPORT jint JNICALL
Java_com_h96_hwstream_UvcNative_nativeFishRun(JNIEnv *env, jobject, jfloat cx, jfloat cy, jfloat side, jfloat minScore, jfloatArray out) {
    if (!g_fish || g_sw <= 0) return -1;
    std::vector<Fish> f;
    const int r = detect(g_fish, g_fin[0], cx, cy, side, minScore, f);
    if (r) return r;
    const int n = std::min((int) f.size(), env->GetArrayLength(out) / 6);
    for (int i = 0; i < n; i++) env->SetFloatArrayRegion(out, i * 6, 6, &f[i].s);
    return n;
}

// Come nativeFishRun su tanti ritagli dello stesso frame: crops = {cx, cy, side} per ognuno. Ritorna {ritaglio, score, cx, cy,
// w, h, tipo} per ogni pesce, null se la NPU sbaglia. Due contesti: mentre uno e' sulla NPU l'altro prepara il ritaglio dopo.
JNIEXPORT jfloatArray JNICALL
Java_com_h96_hwstream_UvcNative_nativeFishScan(JNIEnv *env, jobject, jfloatArray crops, jfloat minScore) {
    if (!g_fish || g_sw <= 0) return nullptr;
    const int n = env->GetArrayLength(crops) / 3;
    std::vector<float> c(n * 3);
    env->GetFloatArrayRegion(crops, 0, n * 3, c.data());
    std::vector<std::vector<Fish>> found(n);
    std::atomic<int> next{0}, err{0};
    auto work = [&](rknn_context ctx, uint8_t *pix) {
        for (int i; !err && (i = next++) < n;) if (int r = detect(ctx, pix, c[i * 3], c[i * 3 + 1], c[i * 3 + 2], minScore, found[i])) err = r;
    };
    if (g_fish2 && n > 1) { std::thread t(work, g_fish2, g_fin[1]); work(g_fish, g_fin[0]); t.join(); }
    else work(g_fish, g_fin[0]);
    if (err) { LOGI("scansione: errore NPU %d", err.load()); return nullptr; }
    std::vector<float> all;
    for (int i = 0; i < n; i++) for (const Fish &f : found[i]) { all.push_back((float) i); all.insert(all.end(), &f.s, &f.s + 6); }
    jfloatArray out = env->NewFloatArray((jsize) all.size());
    if (out) env->SetFloatArrayRegion(out, 0, (jsize) all.size(), all.data());
    return out;
}

} // extern "C"
