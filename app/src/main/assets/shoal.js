// Il banco: pesci in 3D con WebGL2, senza librerie. Un solo contesto disegna per tutti e copia nei canvas della pagina.
(() => {
"use strict";
const S = [104,123,2.34,55,60,152,2.79,56,23,175,2.96,53,6,165,-3.12,56,6,152,-3.07,53,-28,178,-2.92,53,-45,155,-2.65,57,-40,138,-2.58,54,-79,176,-2.54,57,-71,160,-2.48,54,-113,135,-1.99,59,-100,120,-1.89,54,-80,119,-1.95,58,-128,82,-1.48,58,-68,101,-1.5,54,-107,69,-1.3,55,-84,68,-1.11,59,-116,31,-1.09,58,-86,28,-0.82,55,-83,-10,-0.7,58,-49,61,-0.62,55,-51,30,-0.62,58,-18,71,-0.46,58,-46,-4,-0.54,54,-5,35,-0.45,53,-37,-40,-0.48,58,-4,5,-0.47,62,-1,-28,-0.45,53,31,48,-0.48,58,40,12,-0.53,54,75,19,-0.72,58,43,-22,-0.62,57,12,-64,-0.45,57,78,-19,-0.85,54,42,-53,-0.66,54,109,-24,-1.09,59,79,-62,-1.15,58,104,-64,-1.35,55,127,-77,-1.55,58,106,-115,-1.93,55,120,-129,-2.01,58,69,-93,-1.72,54,86,-113,-2.01,59,86,-168,-2.53,58,78,-152,-2.51,54,46,-132,-2.61,54,50,-149,-2.67,58,32,-174,-2.96,53,-2,-164,3.13,56,-2,-150,-3.08,53,-19,-177,2.95,53,-54,-156,2.79,56,-97,-129,2.31,57];   // la S del marchio: x, y, direzione e lunghezza di ogni pesce
const RED = 26;    // il pesce rosso del marchio
const VS = `#version 300 es
in vec3 aP, aN; in vec2 aK; in vec4 iA, iB, iC;
uniform mat4 uVP; out vec3 vN, vW, vL; out vec2 vK; out vec4 vC;
void main(){
  float b = .5 - aP.x, g = iB.w - b * 4.2, A = iC.z; vec3 p = aP, n = aN;
  p.z += A * b * b * sin(g) + iC.w * b * b;
  float d = A * (4.2 * b * b * cos(g) - 2. * b * sin(g)) - 2. * iC.w * b;
  n = normalize(vec3(n.x - n.z * d, n.y, n.z));
  vec3 f = normalize(iB.xyz), s = normalize(cross(f, vec3(0., 1., 0.))), u = cross(s, f);
  vec3 w = iA.xyz + iA.w * (f * p.x + u * p.y + s * p.z);
  vN = f * n.x + u * n.y + s * n.z; vW = w; vL = aP; vK = aK; vC = iC; gl_Position = uVP * vec4(w, 1.);
}`;
// Il colore viene dal disegno della specie. La luce della vasca lo tinge, ma solo in parte: i pesci devono restare riconoscibili.
const FS = `#version 300 es
precision highp float; in vec3 vN, vW, vL; in vec2 vK; in vec4 vC; out vec4 o;
uniform vec3 uEye, uLight; uniform float uDay; uniform vec2 uFog; uniform sampler2D uSkin;
void main(){
  vec3 n = normalize(vN), v = normalize(uEye - vW); float k = dot(n, v); if (k < 0.) { n = -n; k = -k; }
  vec3 r = reflect(-v, n), l = normalize(vec3(.25, .85, .6)), lamp = mix(vec3(1.), uLight, .4), skin = texture(uSkin, vec2(.5 - vL.x, .5 - vL.y)).rgb; skin *= skin;
  float lit = .5 + .75 * max(dot(n, l), 0.) + .2 * n.y; vec3 c = skin * lamp * lit * mix(1.35, 1.1, uDay);
  c += lamp * (pow(max(dot(r, l), 0.), 26.) * .5 * (1. - .7 * vK.y) + pow(1. - k, 3.) * .3 * (1. - uDay));
  c = mix(c, vec3(1., .12, .05) * lit * 1.3, vC.x * .85); c = sqrt(max(c, 0.));
  float a = mix(.18, 1., vC.y) * smoothstep(uFog.y, uFog.x, -vW.z); o = vec4(min(c, 1.) * a, a);
}`;

// L'acqua dietro ai comandi: la luce entra dal bordo del video, coi suoi colori, e si perde scendendo.
const WVS = `#version 300 es
void main(){ gl_Position = vec4(vec2(gl_VertexID & 1, gl_VertexID >> 1) * 4. - 1., 0., 1.); }`;
const WFS = `#version 300 es
precision highp float; out vec4 o; uniform vec2 uSize; uniform float uT, uFrom, uSide, uDay, uDeep; uniform vec3 uLight, uStrip[8]; uniform vec3 uRip[4];
// Su interi: con i decimali certe GPU arrotondano diversamente ai due lati di un raggio e il bordo esce a scalini.
float h2(vec2 p){ uvec2 q = uvec2(ivec2(floor(p)) + 32768); uint n = q.x * 1597334677u ^ q.y * 3812015801u; n = (n ^ (n >> 15)) * 2246822519u; n = (n ^ (n >> 13)) * 3266489917u; return float((n ^ (n >> 16)) >> 8) / 16777215.; }
float n1(float x){ float i = floor(x), f = fract(x); return mix(h2(vec2(i, 7.)), h2(vec2(i + 1., 7.)), f * f * (3. - 2. * f)); }
vec3 strip(float x){ x = clamp(x, 0., 1.) * 7.; int i = int(min(x, 6.)); float f = clamp(x - float(i), 0., 1.); return mix(uStrip[i], uStrip[i + 1], f * f * (3. - 2. * f)); }
float net(vec2 p){ p = mod(p, 6.2831853) - 250.; vec2 i = p; float t = uT * .45 + 23., c = 1.;
  for (int n = 0; n < 4; n++) { float q = t * (1. - 3.5 / float(n + 1)); i = p + vec2(cos(q - i.x) + sin(q + i.y), sin(q - i.y) + cos(q + i.x)); c += 1. / length(vec2(p.x / (sin(i.x + q) / .005), p.y / (cos(i.y + q) / .005))); }
  c = 1.17 - pow(c / 4., 1.4); return clamp(pow(abs(c), 8.), 0., 1.); }
void main(){
  vec2 u = gl_FragCoord.xy / uSize; u.y = 1. - u.y; float asp = uSize.x / uSize.y;
  float d = uSide > .5 ? (u.x - uFrom) * asp : u.y - uFrom, a = uSide > .5 ? u.y : u.x, wide = uSide > .5 ? 1. : asp;
  d = max(d, 0.); vec2 q = vec2(u.x * asp, u.y), push = vec2(0.); float ring = 0.;
  for (int i = 0; i < 4; i++) { float t = uRip[i].z; if (t > 2.4) continue; vec2 v = q - vec2(uRip[i].x * asp, uRip[i].y); float l = length(v), k = l - t * .55, w = exp(-k * k * 9000.) + .45 * exp(-(k + .045) * (k + .045) * 14000.); w *= exp(-t * 2.1); ring += w; push += v / (l + .01) * w * .035; }
  a += push.x; d += push.y;
  float fall = exp(-d * mix(3.1, 4.4, uDeep)), x = (a - .5) * wide;
  vec3 near = strip(a), lit = mix(uLight, near, .3 + .6 * exp(-d * 1.6)); lit = max(mix(vec3(dot(lit, vec3(.3, .59, .11))), lit, 1.9), 0.);
  float fan = x / (d * .9 + .75), s = n1(fan * 9. + uT * .13 + 4.) * n1(fan * 21. - uT * .19 + 60.) + .5 * n1(fan * 31. + uT * .1) * n1(fan * 13. - uT * .07 + 9.); s = smoothstep(.22, .95, s);
  float rays = s * exp(-d * mix(1.7, 2.6, uDeep)) * smoothstep(0., .05, d + .03);
  vec2 c = vec2(x, d) * vec2(7., 7. / (.35 + d * 1.4)) + push * 40.; float web = net(c + 3.) * exp(-d * 3.4) + .35 * net(c * 1.7 + 11.) * exp(-d * 5.);
  float dust = 0.; for (int i = 0; i < 2; i++) { float k = float(i); vec2 g = vec2(q.x + sin(uT * .13 + k) * .05, q.y - uT * (.006 + .005 * k)) * (17. + 11. * k), id = floor(g); float r = h2(id + k * 9.); if (r > .82) dust += smoothstep(.11, .0, length(fract(g) - .25 - .5 * vec2(h2(id + 3.), h2(id + 8.)))) * (.4 + .6 * sin(uT * (.5 + r) + r * 40.)); }
  vec3 night = mix(vec3(.0, .19, .27), vec3(.0, .036, .07), 1. - exp(-d * mix(2.6, 4.2, uDeep))) * (.62 + .3 * lit) + lit * lit * fall * .16 + lit * (rays * .27 + web * .34) + lit * (dust * .3 * exp(-d * .8) + ring * .6);
  vec3 day = mix(vec3(.66, .87, .93), vec3(.9, .965, .985), 1. - exp(-d * 2.4)) * mix(vec3(1.), .55 + .6 * lit, .5 * fall) + vec3(1.) * (rays * .16 + web * .35 + ring * .5) - (vec3(1.) - min(lit, 1.)) * (rays * .22 + fall * .1);
  vec3 col = mix(night, day, uDay); col += (h2(gl_FragCoord.xy) - .5) / 160.; o = vec4(clamp(col, 0., 1.), 1.);
}`;

const lerp = (a, b, k) => a + (b - a) * k, clamp = (v, a, b) => Math.min(b, Math.max(a, v)), ease = (k) => k * k * (3 - 2 * k);
const rnd = (i) => { const x = Math.sin(i * 127.1 + 11.7) * 43758.5453; return x - Math.floor(x); };

const TANG = { thick: 0.2, top: [[0, 0], [0.06, 0.03], [0.14, 0.09], [0.24, 0.22], [0.42, 0.29], [0.62, 0.24], [0.78, 0.07], [0.84, 0.045]], low: [[0, 0.02], [0.06, 0.05], [0.14, 0.1], [0.24, 0.21], [0.42, 0.28], [0.62, 0.23], [0.78, 0.07], [0.84, 0.045]], eye: [0.17, 0.075, 0.021],
  fins: [[[0.2, 0.16], [0.28, 0.36], [0.45, 0.47], [0.62, 0.45], [0.76, 0.3], [0.8, 0.05]], [[0.36, -0.24], [0.5, -0.42], [0.66, -0.4], [0.76, -0.25], [0.8, -0.05]], [[0.24, -0.18], [0.29, -0.34], [0.35, -0.24]], [[0.82, 0.045], [0.94, 0.2], [1, 0.21], [0.965, 0], [1, -0.21], [0.94, -0.2], [0.82, -0.045]]] };
const OVAL = { thick: 0.3, top: [[0, 0], [0.05, 0.07], [0.16, 0.17], [0.36, 0.22], [0.58, 0.19], [0.75, 0.08], [0.82, 0.055]], low: [[0, 0.02], [0.05, 0.07], [0.16, 0.16], [0.36, 0.21], [0.58, 0.18], [0.75, 0.08], [0.82, 0.055]], eye: [0.12, 0.05, 0.024],
  fins: [[[0.2, 0.18], [0.32, 0.29], [0.6, 0.31], [0.76, 0.2], [0.77, 0.07]], [[0.42, -0.2], [0.58, -0.3], [0.75, -0.2], [0.77, -0.07]], [[0.26, -0.18], [0.33, -0.32], [0.37, -0.2]], [[0.8, 0.055], [0.92, 0.14], [1, 0.12], [1, -0.12], [0.92, -0.14], [0.8, -0.055]]] };
const SLIM = { thick: 0.42, top: [[0, 0], [0.05, 0.055], [0.18, 0.1], [0.4, 0.11], [0.65, 0.085], [0.8, 0.055]], low: [[0, 0.015], [0.05, 0.05], [0.18, 0.09], [0.4, 0.1], [0.65, 0.08], [0.8, 0.055]], eye: [0.085, 0.028, 0.02] };
const FORK = { thick: 0.33, top: [[0, 0], [0.06, 0.075], [0.2, 0.155], [0.39, 0.175], [0.61, 0.11], [0.75, 0.05], [0.79, 0.045]], low: [[0, 0.02], [0.06, 0.075], [0.2, 0.145], [0.39, 0.165], [0.61, 0.105], [0.75, 0.05], [0.79, 0.045]], eye: [0.1, 0.032, 0.025],
  fins: [[[0.22, 0.14], [0.3, 0.26], [0.58, 0.23], [0.69, 0.07]], [[0.45, -0.14], [0.58, -0.24], [0.69, -0.06]], [[0.26, -0.13], [0.36, -0.25], [0.38, -0.14]], [[0.77, 0.045], [1, 0.22], [0.87, 0], [1, -0.22], [0.77, -0.045]]] };
const DISC = { thick: 0.17, top: [[0, 0], [0.05, 0.1], [0.16, 0.25], [0.34, 0.35], [0.54, 0.36], [0.72, 0.24], [0.83, 0.08], [0.88, 0.05]], low: [[0, 0.02], [0.05, 0.1], [0.16, 0.24], [0.34, 0.35], [0.54, 0.36], [0.72, 0.24], [0.83, 0.08], [0.88, 0.05]], eye: [0.13, 0.05, 0.026],
  fins: [[[0.18, 0.24], [0.34, 0.41], [0.6, 0.45], [0.78, 0.33], [0.85, 0.08]], [[0.3, -0.33], [0.5, -0.44], [0.7, -0.4], [0.8, -0.28], [0.85, -0.08]], [[0.24, -0.28], [0.3, -0.48], [0.33, -0.3]], [[0.86, 0.05], [0.94, 0.14], [1, 0.13], [1, -0.13], [0.94, -0.14], [0.86, -0.05]]] };
const SPECIES = {
  clown: { thick: 0.44, eye: [0.095, 0.045, 0.026], iris: '#c8641a', top: [[0, 0.02], [0.05, 0.11], [0.18, 0.2], [0.38, 0.235], [0.6, 0.17], [0.76, 0.085], [0.82, 0.08]], low: [[0, 0.02], [0.05, 0.09], [0.18, 0.17], [0.38, 0.2], [0.6, 0.15], [0.76, 0.08], [0.82, 0.08]],
    fins: [[[0.22, 0.18], [0.3, 0.3], [0.42, 0.29], [0.48, 0.25], [0.6, 0.31], [0.7, 0.25], [0.73, 0.09]], [[0.5, -0.15], [0.58, -0.28], [0.68, -0.24], [0.73, -0.08]], [[0.3, -0.16], [0.36, -0.31], [0.44, -0.18]], [[0.79, 0.07], [0.9, 0.17], [0.99, 0.13], [1, 0], [0.99, -0.13], [0.9, -0.17], [0.79, -0.07]]],
    paint(b) { b.body('#f07818', '#ff8a24', '#ffa848'); for (const [x, a, k] of [[0.21, 0.05, 0.02], [0.47, 0.058, 0.045], [0.77, 0.032, 0.004]]) { b.bar(x, a + 0.013, k, '#140a06'); b.bar(x, a, k, '#fdfcf8'); } b.edge('#140a06'); } },
  yellow: { ...TANG, iris: '#e8c020', paint(b) { b.body('#f5cf00', '#ffe11c', '#ffe95a'); b.bar(0.81, 0.012, 0, '#fffdf0'); } },
  purple: { ...TANG, iris: '#e0a030', paint(b) { b.body('#3a1e9c', '#5a34d0', '#4526b0'); b.dots('#241068', 0.2); b.tail('#ffd21a'); } },
  hippo: { ...OVAL, thick: 0.26, iris: '#1a2a6a', paint(b) { b.body('#1646e4', '#2f6cff', '#2458ee'); b.shape('#060a1c', [[0.12, 0.09], [0.3, 0.24], [0.6, 0.22], [0.8, 0.05], [0.8, -0.05], [0.64, -0.05], [0.56, -0.13], [0.4, -0.11], [0.26, 0.02]]); b.shape('#2f6cff', [[0.33, 0.06], [0.42, 0.12], [0.56, 0.1], [0.62, 0.02], [0.5, -0.05], [0.38, -0.03]]); b.tail('#ffd61a'); b.edge('#060a1c'); } },
  flame: { ...OVAL, iris: '#ffb020', paint(b) { b.body('#e83a10', '#ff5a1a', '#ff8a3a'); for (const x of [0.3, 0.41, 0.52, 0.62]) b.bar(x, 0.011, 0.01, '#1a0608', 0.75); b.hem('#2a1aa8'); } },
  copperband: { thick: 0.2, eye: [0.27, 0.06, 0.022], iris: '#d8842a', top: [[0, 0.008], [0.14, 0.022], [0.24, 0.11], [0.4, 0.25], [0.58, 0.25], [0.76, 0.1], [0.83, 0.055]], low: [[0, 0.012], [0.14, 0.025], [0.24, 0.09], [0.4, 0.23], [0.58, 0.24], [0.76, 0.1], [0.83, 0.055]],
    fins: [[[0.34, 0.2], [0.48, 0.36], [0.68, 0.38], [0.8, 0.22], [0.79, 0.07]], [[0.42, -0.22], [0.56, -0.35], [0.74, -0.32], [0.79, -0.07]], [[0.36, -0.2], [0.39, -0.34], [0.45, -0.22]], [[0.81, 0.055], [0.93, 0.13], [1, 0.12], [1, -0.12], [0.93, -0.13], [0.81, -0.055]]],
    paint(b) { b.body('#dfe4ea', '#ffffff', '#eef0f4'); for (const x of [0.27, 0.42, 0.57, 0.73]) { b.bar(x, 0.03, 0.02, '#4a2408'); b.bar(x, 0.024, 0.02, '#f08a1e'); } b.spot(0.7, 0.2, 0.028, '#0a0a12', '#8ab4ff'); } },
  foxface: { ...OVAL, thick: 0.28, iris: '#141414', paint(b) { b.body('#f2c800', '#ffde1e', '#ffe75a'); b.shape('#fbfbf6', [[-0.02, 0.12], [0.2, 0.26], [0.32, 0.05], [0.24, -0.28], [-0.02, -0.12]]); b.shape('#17120e', [[-0.02, 0.03], [0.12, 0.09], [0.24, 0.26], [0.16, 0.26], [0.04, 0.12]]); b.shape('#17120e', [[0.02, -0.03], [0.12, -0.08], [0.34, -0.24], [0.22, -0.28], [0.08, -0.14]]); b.spot(0.62, 0.08, 0.03, '#17120e'); } },
  chromis: { ...FORK, iris: '#dff6ff', paint(b) { b.body('#3cb8a0', '#7ce8cc', '#dcfff2'); } },
  anthias: { ...FORK, iris: '#8a50e8', paint(b) { b.body('#ff6a34', '#ff8450', '#ffc4a4'); b.line([[0.06, 0], [0.28, -0.07]], '#a060ea', 0.014); b.hem('#c060e0'); } },
  cardinal: { ...FORK, iris: '#e8ecf4', fins: [[[0.3, 0.15], [0.42, 0.42], [0.46, 0.3], [0.44, 0.16]], [[0.52, 0.13], [0.72, 0.36], [0.68, 0.08]], [[0.48, -0.13], [0.7, -0.36], [0.68, -0.06]], [[0.28, -0.13], [0.42, -0.4], [0.42, -0.14]], [[0.77, 0.045], [1, 0.24], [0.87, 0], [1, -0.24], [0.77, -0.045]]],
    paint(b) { b.body('#b8bcc8', '#eceef4', '#ffffff'); b.dots('#ffffff', 0.5); for (const [x, w] of [[0.1, 0.02], [0.32, 0.03], [0.55, 0.026]]) b.bar(x, w, 0, '#0c0c14'); } },
  gramma: { ...SLIM, iris: '#ffe060', fins: [[[0.2, 0.09], [0.34, 0.19], [0.66, 0.18], [0.74, 0.07]], [[0.44, -0.09], [0.6, -0.18], [0.74, -0.07]], [[0.24, -0.08], [0.34, -0.22], [0.36, -0.09]], [[0.78, 0.055], [0.95, 0.12], [1, 0], [0.95, -0.12], [0.78, -0.055]]], paint(b) { b.body('#7a22d8', '#9c38ee', '#b860ff'); b.fade(0.42, 0.6, '#ffc21e'); } },
  sixline: { ...SLIM, iris: '#ff5a3a', fins: [[[0.2, 0.09], [0.3, 0.16], [0.7, 0.15], [0.76, 0.06]], [[0.45, -0.09], [0.55, -0.15], [0.74, -0.13], [0.76, -0.06]], [[0.78, 0.055], [0.95, 0.1], [1, 0], [0.95, -0.1], [0.78, -0.055]]], paint(b) { b.body('#d8661e', '#f08a34', '#ffb060'); for (let i = 0; i < 6; i++) b.line([[0.1, 0.075 - i * 0.03], [0.78, 0.05 - i * 0.02]], '#3a2ad8', 0.0085); b.tail('#3aa070'); } },
  firefish: { ...SLIM, iris: '#141420', fins: [[[0.2, 0.08], [0.25, 0.42], [0.28, 0.2], [0.33, 0.1]], [[0.36, 0.1], [0.5, 0.17], [0.74, 0.14], [0.76, 0.055]], [[0.44, -0.09], [0.58, -0.16], [0.74, -0.13], [0.76, -0.055]], [[0.78, 0.055], [0.96, 0.11], [1, 0], [0.96, -0.11], [0.78, -0.055]]], paint(b) { b.body('#f2ead8', '#fffaf0', '#ffffff'); b.fade(0.42, 0.72, '#e0281a'); b.shape('#ffe27a', [[-0.02, 0.08], [0.12, 0.08], [0.1, -0.07], [-0.02, -0.07]]); b.edge('#4a0c10'); } },
  tetra: { ...FORK, iris: '#e8f4ff', paint(b) { b.body('#35543f', '#c8d4d0', '#f2f6f2'); b.shape('#ee1c28', [[0.4, 0], [0.8, 0], [0.8, -0.06], [0.42, -0.1]]); b.line([[0.05, 0.05], [0.76, 0.03]], '#26dcff', 0.05); } },
  arancio: { ...DISC, iris: '#e02a1a', paint(b) { b.body('#e85a14', '#ff8a26', '#ffb45a'); b.dots('#fff6e4', 0.85); b.edge('#d8261a'); } },
  cobalto: { ...DISC, iris: '#e8402a', paint(b) { b.body('#1f74b8', '#4cb4dc', '#8adcea'); for (let i = 0; i < 9; i++) b.line([[0.1, 0.3 - i * 0.075], [0.4, 0.33 - i * 0.08], [0.82, 0.26 - i * 0.066]], '#0f4a8a', 0.014); b.bar(0.14, 0.012, 0.02, '#123a6a', 0.6); b.edge('#e0502a'); } },
  rubino: { ...DISC, iris: '#ffd040', paint(b) { b.body('#c0220e', '#f2461c', '#ff7434'); b.shape('#ffc858', [[-0.02, 0.1], [0.12, 0.2], [0.17, 0], [0.12, -0.22], [-0.02, -0.12]]); b.edge('#8a1208'); } },
  scalare: { ...DISC, thick: 0.15, iris: '#e03a20', fins: [[[0.3, 0.3], [0.46, 0.42], [0.7, 0.5], [0.76, 0.42], [0.84, 0.08]], [[0.36, -0.33], [0.5, -0.44], [0.74, -0.5], [0.78, -0.4], [0.84, -0.08]], [[0.24, -0.28], [0.34, -0.5], [0.33, -0.3]], [[0.86, 0.05], [0.95, 0.17], [1, 0.19], [0.97, 0], [1, -0.19], [0.95, -0.17], [0.86, -0.05]]], paint(b) { b.body('#c4ccd2', '#f2f5f6', '#ffffff'); b.shape('#f4b83a', [[0, 0.04], [0.1, 0.2], [0.26, 0.32], [0.24, 0.1]]); for (const [x, w] of [[0.13, 0.016], [0.36, 0.03], [0.62, 0.036], [0.84, 0.018]]) b.bar(x, w, 0.01, '#15161c'); } },
  rummy: { ...FORK, iris: '#ffe9d8', paint(b) { b.body('#8fa39a', '#e2e9e6', '#ffffff'); b.shape('#e8201c', [[-0.02, 0.1], [0.17, 0.14], [0.24, 0], [0.17, -0.12], [-0.02, -0.1]]); for (const y of [0.13, 0, -0.13]) b.line([[0.86, y * 0.7], [0.98, y * 1.3]], '#14161c', 0.034); } },
  argento: { ...FORK, iris: '#dfe9ee', paint(b) { b.body('#4d6f86', '#e6eef2', '#ffffff'); b.line([[0.08, 0.05], [0.76, 0.03]], '#ffffff', 0.012); } }
};
// I branchi che si possono scegliere. L'ordine alterna forme e colori: vicini mai uguali.
const SCHOOLS = {
  misto: ['clown', 'hippo', 'arancio', 'chromis', 'yellow', 'gramma', 'scalare', 'flame', 'tetra', 'copperband', 'cobalto', 'anthias', 'foxface', 'cardinal', 'rubino', 'purple', 'firefish'],
  barriera: ['clown', 'hippo', 'yellow', 'gramma', 'copperband', 'anthias', 'purple', 'flame', 'chromis', 'foxface', 'cardinal', 'sixline', 'firefish'],
  amazzonia: ['arancio', 'tetra', 'scalare', 'rummy', 'cobalto', 'tetra', 'rubino', 'rummy'],
  pagliacci: ['clown'], neon: ['tetra'], argento: ['argento']
};

// Una specie e' un disegno di lato: profilo, pinne e colori. Il corpo si tornisce dal profilo, le pinne restano piatte.
function curve(pts, n) {
  const l = pts.length, at = (i) => pts[clamp(i, 0, l - 1)];
  return Array.from({ length: n + 1 }, (_, k) => { const p = (l - 1) * k / n, i = Math.min(Math.floor(p), l - 2), t = p - i; return [0, 1].map((j) => { const a = at(i - 1)[j], b = at(i)[j], c = at(i + 1)[j], d = at(i + 2)[j], u = (c - a) / 2, v = (d - b) / 2; return (2 * b - 2 * c + u + v) * t ** 3 + (3 * c - 3 * b - 2 * u - v) * t * t + u * t + b; }); });
}
// Triangoli di un contorno qualsiasi: si toglie un orecchio alla volta.
function ears(p) {
  const area = (a, b, c) => (p[b][0] - p[a][0]) * (p[c][1] - p[a][1]) - (p[b][1] - p[a][1]) * (p[c][0] - p[a][0]), left = p.map((_, i) => i), out = []; let turn = 0; for (let i = 0; i < p.length; i++) { const q = p[(i + 1) % p.length]; turn += p[i][0] * q[1] - q[0] * p[i][1]; } if (turn < 0) left.reverse();
  for (let guard = 0; left.length > 3 && guard < 900; guard++) { const i = guard % left.length, a = left[(i + left.length - 1) % left.length], b = left[i], c = left[(i + 1) % left.length]; if (area(a, b, c) <= 0 || left.some((k) => k !== a && k !== b && k !== c && area(a, b, k) > 0 && area(b, c, k) > 0 && area(c, a, k) > 0)) continue; out.push(a, b, c); left.splice(i, 1); }
  return left.length === 3 ? out.concat(left) : out;
}
function mesh({ top, low, thick, fins }) {
  const P = [], K = [], I = [], N = 18, M = 12, end = top.at(-1)[0], add = (x, y, z, h, fin) => { P.push(.5 - x, y, z); K.push(h, fin); return P.length / 3 - 1; };
  const at = (t, x) => { let i = 1; while (i < t.length - 1 && t[i][0] < x) i++; const [a, b] = [t[i - 1], t[i]], k = clamp((x - a[0]) / (b[0] - a[0]), 0, 1); return lerp(a[1], b[1], ease(k) * .5 + k * .5); }, girth = (x) => (at(top, x) + at(low, x)) / 2 * thick * (1 + .55 * (1 - x));
  for (let i = 0; i <= N; i++) { const x = end * (i / N) ** 1.25, a = at(top, x), b = at(low, x), w = girth(x); for (let j = 0; j <= M; j++) { const t = j / M * 2 * Math.PI, c = Math.cos(t); add(x, (a - b) / 2 + (a + b) / 2 * c, w * Math.sin(t), c, 0); } }
  for (let i = 0; i < N; i++) for (let j = 0; j < M; j++) { const a = i * (M + 1) + j, b = a + M + 1; I.push(a, a + 1, b, b, a + 1, b + 1); }
  for (const f of fins) { const o = curve(f, f.length * 3), s = P.length / 3; o.forEach(([x, y]) => add(x, y, 0, .2, 1)); for (const i of ears(o)) I.push(s + i); }
  for (const side of [1, -1]) { const w = girth(.32) * .92, q = [[.29, -.04, w], [.4, .045, w + .05], [.45, -.03, w + .085], [.41, -.1, w + .05]].map(([x, y, z]) => add(x, y, side * z, 0, 1)); I.push(q[0], q[1], q[2], q[0], q[2], q[3]); }
  const Q = new Float32Array(P.length); for (let i = 0; i < I.length; i += 3) { const [a, b, c] = [I[i] * 3, I[i + 1] * 3, I[i + 2] * 3], u = [0, 1, 2].map((k) => P[b + k] - P[a + k]), v = [0, 1, 2].map((k) => P[c + k] - P[a + k]), n = [u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]]; for (const q of [a, b, c]) for (let k = 0; k < 3; k++) Q[q + k] += n[k]; }
  for (let i = 0; i <= N; i++) { const a = i * (M + 1) * 3, b = a + M * 3; for (let k = 0; k < 3; k++) Q[a + k] = Q[b + k] = Q[a + k] + Q[b + k]; }
  return { P: new Float32Array(P), N: Q, K: new Float32Array(K), I: new Uint16Array(I) };
}
const SIZE = 512;
function brush(c, s) {
  let seed = 1; const chance = () => rnd(seed++);
  const X = (x) => x * SIZE, Y = (y) => (0.5 - y) * SIZE, trace = (pts) => { c.beginPath(); curve(pts, pts.length * 6).forEach((p, i) => c[i ? 'lineTo' : 'moveTo'](X(p[0]), Y(p[1]))); };
  const outline = () => { c.beginPath(); s.top.forEach(([x, y]) => c.lineTo(X(x), Y(y))); [...s.low].reverse().forEach(([x, y]) => c.lineTo(X(x), Y(-y))); c.closePath(); };
  const b = {
    body(dark, mid, pale) { const g = c.createLinearGradient(0, Y(0.26), 0, Y(-0.26)); g.addColorStop(0, dark); g.addColorStop(0.5, mid); g.addColorStop(1, pale); c.fillStyle = g; c.fillRect(0, 0, SIZE, SIZE); },
    bar(x, half, bulge, colour, reach = 1) { c.fillStyle = colour; c.beginPath(); c.moveTo(X(x - half), Y(0.5 * reach)); c.quadraticCurveTo(X(x - half - bulge), Y(0), X(x - half), Y(-0.5 * reach)); c.lineTo(X(x + half), Y(-0.5 * reach)); c.quadraticCurveTo(X(x + half + bulge), Y(0), X(x + half), Y(0.5 * reach)); c.fill(); },
    shape(colour, pts) { trace([...pts, pts[0]]); c.fillStyle = colour; c.fill(); }, line(pts, colour, w) { trace(pts); c.strokeStyle = colour; c.lineWidth = w * SIZE; c.lineCap = 'round'; c.stroke(); },
    tail(colour) { c.fillStyle = colour; c.beginPath(); c.moveTo(X(0.79), Y(0)); c.lineTo(X(0.9), Y(0.3)); c.lineTo(SIZE, Y(0.3)); c.lineTo(SIZE, Y(-0.3)); c.lineTo(X(0.9), Y(-0.3)); c.fill(); },
    fade(x0, x1, colour) { const g = c.createLinearGradient(X(x0), 0, X(x1), 0); g.addColorStop(0, `${colour}00`); g.addColorStop(1, colour); c.fillStyle = g; c.fillRect(X(x0), 0, SIZE, SIZE); },
    dots(colour, a) { c.fillStyle = colour; c.globalAlpha = a; for (let i = 0; i < 260; i++) { c.beginPath(); c.arc(chance() * SIZE, chance() * SIZE, 1 + chance() * 2.4, 0, 7); c.fill(); } c.globalAlpha = 1; },
    spot(x, y, r, colour, ring) { if (ring) { c.fillStyle = ring; c.beginPath(); c.arc(X(x), Y(y), r * 1.3 * SIZE, 0, 7); c.fill(); } c.fillStyle = colour; c.beginPath(); c.arc(X(x), Y(y), r * SIZE, 0, 7); c.fill(); },
    edge(colour) { c.strokeStyle = colour; c.lineWidth = 0.026 * SIZE; for (const f of s.fins) { trace([...f]); c.stroke(); } }, hem(colour) { c.strokeStyle = colour; c.lineWidth = 0.035 * SIZE; for (const f of s.fins.slice(0, 2)) { trace(f.slice(Math.floor(f.length / 2))); c.stroke(); } }
  };
  s.paint(b);
  // Fin rays, then the body over them: scales, gill cover, mouth and the shade under the belly.
  c.save(); c.beginPath(); c.rect(0, 0, SIZE, SIZE); s.top.forEach(([x, y]) => c.lineTo(X(x), Y(y))); [...s.low].reverse().forEach(([x, y]) => c.lineTo(X(x), Y(-y))); c.clip('evenodd');
  for (let i = 0; i < 90; i++) { const x = i / 90, tail = x > 0.8; c.strokeStyle = i % 2 ? 'rgba(0,0,0,.2)' : 'rgba(255,255,255,.2)'; c.lineWidth = 2; c.beginPath(); if (tail) { const y = ((i - 72) / 18 - 0.5) * 0.5; c.moveTo(X(0.8), Y(y * 0.2)); c.lineTo(SIZE, Y(y)); } else { c.moveTo(X(x), Y(0.02)); c.lineTo(X(x + 0.13), Y(0.5)); c.moveTo(X(x), Y(-0.02)); c.lineTo(X(x + 0.13), Y(-0.5)); } c.stroke(); }
  c.restore(); c.save(); outline(); c.clip();
  const step = 15; for (let row = 0, y = 0; y < SIZE; y += step * 0.5, row++) for (let x = (row % 2) * step * 0.5; x < SIZE * 0.86; x += step) { if (x < SIZE * 0.2) continue; c.strokeStyle = 'rgba(0,0,0,.13)'; c.lineWidth = 1.2; c.beginPath(); c.arc(x, y, step * 0.52, 1.9, 4.4); c.stroke(); c.strokeStyle = 'rgba(255,255,255,.13)'; c.beginPath(); c.arc(x + 1.5, y, step * 0.5, 1.9, 4.4); c.stroke(); }
  const shade = c.createLinearGradient(0, Y(0.3), 0, Y(-0.3)); shade.addColorStop(0, 'rgba(0,0,20,.28)'); shade.addColorStop(0.35, 'rgba(0,0,0,0)'); shade.addColorStop(1, 'rgba(255,255,255,.1)'); c.fillStyle = shade; c.fillRect(0, 0, SIZE, SIZE);
  const [ex, ey, er] = s.eye; c.strokeStyle = 'rgba(0,0,0,.32)'; c.lineWidth = 3; c.beginPath(); c.arc(X(ex + 0.02), Y(ey - 0.05), 0.115 * SIZE, -0.95, 1.05); c.stroke(); c.beginPath(); c.moveTo(X(0), Y(-0.004)); c.quadraticCurveTo(X(0.025), Y(-0.012), X(0.045), Y(-0.026)); c.stroke(); c.restore();
  for (const [k, f] of [[1.55, 'rgba(0,0,0,.35)'], [1.35, s.iris], [0.8, '#040508']]) { c.fillStyle = f; c.beginPath(); c.arc(X(ex), Y(ey), er * k * SIZE, 0, 7); c.fill(); }
}


const MAX = 128, STRIDE = 12, inst = new Float32Array(MAX * STRIDE);
let gl, cv, prog, wet, U, X, bodies = {}, school = SCHOOLS.misto, dead = false, lost = false, light = [.86, .95, 1], lightTo = light, strip = new Float32Array(24).fill(.9), stripTo = strip;
function start() {
  if (gl || dead) return gl;
  cv = document.createElement('canvas'); gl = cv.getContext('webgl2', { antialias: true, alpha: true, premultipliedAlpha: true, powerPreference: 'low-power' });
  if (!gl) return lost ? null : fail();
  const make = (v, f, names) => {
    const p = gl.createProgram(); for (const [t, s] of [[gl.VERTEX_SHADER, v], [gl.FRAGMENT_SHADER, f]]) { const h = gl.createShader(t); gl.shaderSource(h, s); gl.compileShader(h); gl.attachShader(p, h); }
    gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) { console.warn('banco 3D:', gl.getProgramInfoLog(p), ...gl.getAttachedShaders(p).map((h) => gl.getShaderInfoLog(h))); return []; }
    return [p, Object.fromEntries(names.map((n) => [n, gl.getUniformLocation(p, n)]))];
  };
  [prog, U] = make(VS, FS, ['uVP', 'uEye', 'uLight', 'uDay', 'uFog', 'uSkin']); [wet, X] = make(WVS, WFS, ['uSize', 'uT', 'uFrom', 'uSide', 'uDay', 'uDeep', 'uLight', 'uStrip', 'uRip']);
  if (!prog || !wet) return fail();
  inst.buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, inst.buf); gl.bufferData(gl.ARRAY_BUFFER, inst.byteLength, gl.DYNAMIC_DRAW); bodies = {};
  gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
  cv.addEventListener('webglcontextlost', () => { gl = null; lost = true; });   // al prossimo disegno se ne apre uno nuovo
  return gl;
}
// Maglia e disegno di una specie, fatti la prima volta che serve.
function body(name) {
  if (bodies[name]) return bodies[name];
  const s = SPECIES[name], m = mesh(s), vao = gl.createVertexArray(), tall = Math.max(...s.fins.flat().map((q) => Math.abs(q[1]))) * 2; gl.bindVertexArray(vao);
  const buf = (data, name, size) => { const a = gl.getAttribLocation(prog, name); gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, size, gl.FLOAT, false, 0, 0); };
  buf(m.P, 'aP', 3); buf(m.N, 'aN', 3); buf(m.K, 'aK', 2); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, m.I, gl.STATIC_DRAW); gl.bindBuffer(gl.ARRAY_BUFFER, inst.buf);
  ['iA', 'iB', 'iC'].forEach((n, i) => { const a = gl.getAttribLocation(prog, n); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 4, gl.FLOAT, false, STRIDE * 4, i * 16); gl.vertexAttribDivisor(a, 1); });
  const big = Object.assign(document.createElement('canvas'), { width: SIZE, height: SIZE }), small = Object.assign(document.createElement('canvas'), { width: 256, height: 256 }), pen = small.getContext('2d'); brush(big.getContext('2d'), s); pen.imageSmoothingQuality = 'high'; pen.drawImage(big, 0, 0, 256, 256);
  const skin = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, skin); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, small); gl.generateMipmap(gl.TEXTURE_2D); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR); for (const k of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, k, gl.CLAMP_TO_EDGE);
  return bodies[name] = { vao, skin, count: m.I.length, fit: 1.12 / Math.hypot(1, tall), slim: clamp(.5 / tall, .62, 1) };   // fit: chi e' alto si fa piu' corto; slim: ancora di piu', dove stanno fitti
}
function fail() { dead = true; gl = null; document.documentElement.classList.add('flat'); return null; }

// Camera di fronte: a z = 0 il lato corto del canvas vale 2 unita'.
const EYE = 5.2;
const room = (w, h) => { if (cv.width < w || cv.height < h) { cv.width = Math.max(cv.width, w); cv.height = Math.max(cv.height, h); } gl.viewport(0, 0, w, h); gl.enable(gl.SCISSOR_TEST); gl.scissor(0, 0, w, h); };
const copy = (v, w, h) => { v.ctx.clearRect(0, 0, w, h); v.ctx.drawImage(cv, 0, cv.height - h, w, h, 0, 0, w, h); };
function draw(v, list) {
  const w = v.el.width, h = v.el.height, g = gl; if (!w || !h) return; room(w, h);
  g.useProgram(prog); g.enable(g.DEPTH_TEST);
  const m = Math.min(w, h), sx = m / w, sy = m / h, n = .5, f = 30;
  g.clearColor(0, 0, 0, 0); g.clear(g.COLOR_BUFFER_BIT | g.DEPTH_BUFFER_BIT);
  g.uniformMatrix4fv(U.uVP, false, [EYE * sx, 0, 0, 0, 0, EYE * sy, 0, 0, 0, 0, -(f + n) / (f - n), -1, 0, 0, (-(f + n) * -EYE - 2 * f * n) / (f - n), EYE]);
  g.uniform3f(U.uEye, 0, 0, EYE); g.uniform3fv(U.uLight, light); g.uniform1f(U.uDay, v.day); g.uniform2fv(U.uFog, v.fog);
  list.sort((a, b) => a.p[2] - b.p[2]);   // trasparenti: prima i lontani
  const by = {}, crew = v.crew ?? school; for (const q of list) (by[crew[q.i % crew.length]] ??= []).push(q);
  for (const name in by) {
    const b = body(name); by[name].forEach((q, i) => inst.set([...q.p, q.size * q.grow * b.fit * (v.tight ? b.slim : 1), ...q.h, q.beat, q.red, q.lit, q.amp, q.bend], i * STRIDE));
    g.bindVertexArray(b.vao); g.bindTexture(g.TEXTURE_2D, b.skin); g.bindBuffer(g.ARRAY_BUFFER, inst.buf); g.bufferSubData(g.ARRAY_BUFFER, 0, inst.subarray(0, by[name].length * STRIDE)); g.drawElementsInstanced(g.TRIANGLES, b.count, g.UNSIGNED_SHORT, 0, by[name].length);
  }
  copy(v, w, h);
}

const born = (n, size) => Array.from({ length: n }, (_, i) => ({ i, a: rnd(i), b: rnd(i + 50.3), c: rnd(i + 91.7), d: rnd(i + 133.1), p: [0, 0, 0], v: [0, 0, 0], h: [1, 0, 0], beat: rnd(i + 7) * 6.3, size: size * (.82 + .36 * rnd(i + 23)), grow: 1, red: 0, lit: 1, amp: .2, bend: 0, new: true }));
// Ogni pesce insegue il suo posto con la propria prontezza: il ritardo fa la scia.
function follow(q, to, dir, k, dt, speed) {
  if (q.new) { q.p = [...to]; q.new = false; const l = Math.hypot(...dir); q.h = dir.map((x) => x / l); }
  for (let j = 0; j < 3; j++) { q.v[j] += ((to[j] - q.p[j]) * k * k - q.v[j] * 1.8 * k) * dt; q.p[j] += q.v[j] * dt; }
  const l = Math.hypot(...dir) || 1, r = 1 - Math.exp(-dt * (3 + 4 * q.d)), was = Math.atan2(q.h[2], q.h[0]); let s = 0;
  for (let j = 0; j < 3; j++) { q.h[j] = lerp(q.h[j], dir[j] / l + q.v[j] * .25, r); s += q.h[j] ** 2; }
  s = Math.sqrt(s) || 1; for (let j = 0; j < 3; j++) q.h[j] /= s;
  let turn = Math.atan2(q.h[2], q.h[0]) - was; turn -= Math.round(turn / 6.2832) * 6.2832;
  q.bend = lerp(q.bend, clamp(turn / Math.max(dt, .001) * .12, -.4, .4), r); q.beat += dt * speed;
}

const TILT = .92, ct = Math.cos(TILT), sn = Math.sin(TILT);   // il giro e' inclinato: dietro si allontana, davanti passa vicino
const KINDS = {
  // Acqua a tutto schermo, dietro a tutto. from = dove finisce il video; side = il video sta a sinistra invece che sopra.
  water(v) {
    const s = { from: 0, side: 0, deep: 0, deepTo: 0, rip: [9, 9, 9, 9].map((t) => [0, 0, t]), n: 0 }; v.res = .75;
    return { api: { from(f) { s.from = f; v.wake(); }, side(on) { s.side = on ? 1 : 0; v.wake(); }, deep(k) { s.deepTo = +k; v.wake(); }, ripple(x, y) { if (calm.matches) return; s.rip[s.n++ % 4] = [x, y, 0]; v.wake(2600); } }, paint(dt, still) {
      s.deep = lerp(s.deep, s.deepTo, still ? 1 : 1 - Math.exp(-dt * 3.5)); for (const q of s.rip) q[2] += dt;
      const w = v.el.width, h = v.el.height, g = gl; if (!w || !h) return; room(w, h); g.useProgram(wet); g.bindVertexArray(null); g.disable(g.DEPTH_TEST);
      g.uniform2f(X.uSize, w, h); g.uniform1f(X.uT, v.t); g.uniform1f(X.uFrom, s.from); g.uniform1f(X.uSide, s.side); g.uniform1f(X.uDay, v.day); g.uniform1f(X.uDeep, s.deep); g.uniform3fv(X.uLight, light); g.uniform3fv(X.uStrip, strip); g.uniform3fv(X.uRip, s.rip.flat());
      g.drawArrays(g.TRIANGLES, 0, 3); copy(v, w, h);
    } };
  },
  // Joystick: fermo, il banco gira piano attorno alla maniglia; spinto, si volta da quel lato e si mette in file regolari.
  stick(v) {
    const N = 68, s = { x: 0, y: 0, m: 0, fast: 0, tx: 0, ty: 0, power: 0, dir: null }; v.fog = [.45, 1.7];
    const fishes = born(N, .25).map((q) => Object.assign(q, { a: (q.i * .381966) % 1, r: .5 + .42 * q.b ** .8 }));
    // Posti in fila: un reticolo sfalsato su tre strati, tagliato a forma di branco.
    const seats = [-1, 0, 1].flatMap((z) => [-3, -2, -1, 0, 1, 2, 3].flatMap((l) => Array.from({ length: 11 }, (_, k) => ({ along: (k - 5) * .215 + ((l + z) & 1) * .107, lane: l * .185 + z * .06, deep: z * .24 })))).map((o) => ({ ...o, far: (o.along / .86) ** 2 + (o.lane / .56) ** 2 + (o.deep / .42) ** 2 })).sort((a, b) => a.far - b.far).slice(0, N).sort((a, b) => b.along - a.along);
    // Chi e' gia' da quella parte va davanti, e di lato si tiene l'ordine: cosi' nessuno si incrocia.
    const muster = (ux, uy) => {
      const at = fishes.map((q) => ({ q, f: q.p[0] * ux + q.p[1] * uy, l: q.p[0] * -uy + q.p[1] * ux })).sort((a, b) => b.f - a.f);
      for (let k = 0; k < N; k += 8) { const here = seats.slice(k, k + 8).sort((a, b) => a.lane - b.lane); at.slice(k, k + 8).sort((a, b) => a.l - b.l).forEach((o, i) => { o.q.seat = here[i]; }); }
      s.dir = Math.atan2(uy, ux);
    };
    return { api: { push(x, y, power = Math.hypot(x, y)) { s.tx = x; s.ty = y; s.power = power; v.wake(); } }, step(dt, still) {
      const go = (r) => still ? 1 : 1 - Math.exp(-dt * r), want = Math.min(1, Math.hypot(s.tx, s.ty)), on = want > .12; if (on || still) { s.x = lerp(s.x, s.tx, go(9)); s.y = lerp(s.y, s.ty, go(9)); }
      s.m = lerp(s.m, on ? 1 : 0, go(on ? 6 : 2)); s.fast = lerp(s.fast, s.power >= 1.5 ? 1 : 0, go(9));
      const l = Math.hypot(s.x, s.y) || 1, ux = s.x / l, uy = -s.y / l, m = ease(clamp(s.m, 0, 1)), flow = [ux, uy * .9, -uy * .44], side = [-uy, ux * .9, -ux * .44], ahead = .2 * Math.min(1, l) + .08 * s.fast;
      if (on) { let turn = s.dir === null ? 9 : Math.atan2(uy, ux) - s.dir; turn -= Math.round(turn / 6.2832) * 6.2832; if (s.dir === null || Math.abs(turn) > .7) muster(ux, uy); } else if (s.m < .05) s.dir = null;
      for (const q of fishes) {
        const w = still ? 0 : Math.sin(v.t * .35 + q.c * 40) * .035, R = q.r + w, a = q.a * 6.2832 + v.t * .15, ca = Math.cos(a), sa = Math.sin(a), lift = (q.c - .5) * .34 + w;
        let to = [R * ca, R * sa * ct + lift * sn, -R * sa * sn + lift * ct], dir = [-sa, ca * ct, -ca * sn];
        if (q.seat && m > .001) { const o = q.seat, f = ahead + o.along * (.92 + .12 * s.fast), wave = still ? 0 : Math.sin(v.t * (2.2 + 2.5 * s.fast) + o.along * 3) * .022; to = to.map((x, j) => lerp(x, flow[j] * f + side[j] * (o.lane + wave) + [0, .44, .9][j] * o.deep, m)); dir = dir.map((x, j) => lerp(x, flow[j] * 1.6, m)); }
        q.amp = .15 + .08 * m + .08 * s.fast; follow(q, to, dir, still ? 60 : 4.5 + 3.5 * m + q.d, still ? .016 : dt, 2.6 + 5 * m + 7 * s.fast);
      }
      return fishes;
    } };
  },
  // Anteprima di un branco nelle impostazioni: tre o quattro pesci in fila.
  row(v) {
    const n = Math.min(4, new Set(v.crew).size), fishes = born(n, 1); v.fog = [9, 10];
    return { api: {}, step(dt, still) { const wide = v.el.width / v.el.height; for (const q of fishes) { const w = still ? 0 : Math.sin(v.t * .9 + q.i * 1.7) * .06; q.p = [(q.i - (n - 1) / 2) * wide * 2 / (n + .15), w, 0]; q.h = [.95, 0, .3]; q.size = Math.min(1.75, wide * 1.7 / n); q.amp = .14; q.beat += dt * 3; } return fishes; } };
  },
  // Il marchio: la S si compone da un banco sparso; con fill si accende pesce per pesce.
  mark(v) {
    const n = S.length / 4, fishes = born(n, 1), s = { fill: null, t0: null }; v.fog = [2, 4]; v.tight = true;
    return { api: { fill(f) { s.fill = f; v.wake(); } }, step(dt, still) {
      s.t0 ??= v.t; const age = still ? 9 : v.t - s.t0, on = s.fill === null ? n : Math.floor(s.fill * n), yaw = still ? .22 : Math.sin(v.t * .32) * .42, cy = Math.cos(yaw), sy = Math.sin(yaw), tall = Math.min(1, v.el.height / v.el.width), u = .94 * (v.el.height <= v.el.width ? 1 : Math.min(1.35, v.el.height / v.el.width)) / 205;
      fishes.forEach((q) => {
        const [x, y, a, len] = S.slice(q.i * 4, q.i * 4 + 4), wave = still ? 0 : Math.sin(v.t * 1.3 - q.i * .32), z = Math.sin(q.i / n * 6.2832 * 1.5) * 34 + (q.b - .5) * 30 + wave * 7, k = ease(clamp((age - q.i / n * .8) / 1.5, 0, 1)), far = q.a * 6.2832;
        const X = x + wave * 1.5, to = [(X * cy + z * sy) * u, y * u, (-X * sy + z * cy) * u], from = [Math.cos(far + v.t * .4) * 2.1, Math.sin(far) * 1.1 * tall, -1.2 - q.b * 1.5];
        const hx = Math.cos(a), hy = Math.sin(a) * .93, hz = .3 * Math.sin(q.i * .32 + 1); q.p = to.map((t, j) => lerp(from[j], t, k)); const go = [hx * cy + hz * sy, hy, -hx * sy + hz * cy], come = to.map((t, j) => t - from[j]);
        q.h = go.map((t, j) => lerp(come[j], t, ease(k))); const l = Math.hypot(...q.h) || 1; q.h = q.h.map((t) => t / l);
        q.size = len * u * 1.12; const r = still ? 1 : 1 - Math.exp(-dt * 4); q.red = s.fill === null ? lerp(q.red, q.i === RED && school === SCHOOLS.argento ? 1 : 0, r) : q.i === on ? 1 : 0; q.lit = lerp(q.lit, q.i <= on ? 1 : .16, r);
        q.amp = .13 + .12 * (1 - k); q.beat += dt * (4 + 8 * (1 - k)); q.bend = 0;
      });
      return [...fishes];
    } };
  }
};

const views = new Set(), calm = matchMedia('(prefers-reduced-motion: reduce)');
let last = 0, on = false;
function tick(now) {
  const dt = Math.min(.05, (now - last) / 1000), busy = [...views].some((v) => v.seen && now < v.busy);
  if (!busy && now - last < 30) return requestAnimationFrame(tick);   // a riposo bastano 30 fotogrammi al secondo
  last = now; let alive = false;
  const ease1 = 1 - Math.exp(-dt * 1.6); light = light.map((x, i) => lerp(x, lightTo[i], ease1)); strip = strip.map((x, i) => lerp(x, stripTo[i], ease1));
  for (const v of views) {
    if (!v.el.isConnected) { v.gone(); continue; }
    if (!v.seen || (calm.matches && now > v.busy)) continue;
    if (!start()) return void (on = false);
    alive = true;
    if (now > v.look) { v.look = now + 700; v.shown = !v.el.checkVisibility || v.el.checkVisibility({ opacityProperty: true, visibilityProperty: true }); const c = getComputedStyle(v.el).color.match(/[\d.]+/g).map(Number); v.day = c[0] + c[1] + c[2] < 330 ? 1 : 0; }   // testo scuro = tema giorno
    if (!v.shown) continue;   // comandi spariti a schermo intero: niente lavoro
    if (!calm.matches) v.t += dt;
    if (v.kind.paint) v.kind.paint(dt, calm.matches); else draw(v, v.kind.step(dt, calm.matches).slice());
  }
  on = alive && !document.hidden; if (on) requestAnimationFrame(tick);
}
function run() { if (!on && !dead) { on = true; last = performance.now() - 16; requestAnimationFrame(tick); } }
document.addEventListener('visibilitychange', () => { if (!document.hidden) run(); });

window.Shoal = {
  kinds: Object.keys(KINDS),
  school(name) { school = SCHOOLS[name] ?? SCHOOLS.misto; for (const v of views) v.wake(); },
  // kind: water, stick, mark o row (anteprima del branco crew). reach = quanto si sposta il banco a fondo corsa, in mezzi lati del canvas.
  mount(el, kind, { reach = .42, crew } = {}) {
    if (!start()) return null;
    const v = { el, ctx: el.getContext('2d'), t: rnd(views.size) * 20, seen: false, busy: 0, look: 0, day: 0, reach, crew: SCHOOLS[crew], fog: [1, 3], res: 0, wake(ms = 900) { v.busy = Math.max(v.busy, performance.now() + ms); run(); } };
    const size = new ResizeObserver(() => { const d = v.res || Math.min(2, devicePixelRatio || 1), w = Math.round(el.clientWidth * d), h = Math.round(el.clientHeight * d); if (el.width !== w || el.height !== h) { el.width = w; el.height = h; v.wake(); } });
    const eye = new IntersectionObserver((l) => { v.seen = l.at(-1).isIntersecting; if (v.seen) v.wake(); }); v.gone = () => { size.disconnect(); eye.disconnect(); views.delete(v); };
    v.kind = KINDS[kind](v); size.observe(el); eye.observe(el); views.add(v); return v.kind.api;
  },
  // Guarda il video (img, canvas o video) e ne prende la luce: media di tutto e 8 colori lungo il bordo verso i comandi.
  // In ogni striscia pesano di piu' i punti vivi: un pesce arancione deve dare luce arancione anche se occupa poco.
  sample(src, side = false) {
    try {
      const a = (this.eye ??= Object.assign(document.createElement('canvas'), { width: 24, height: 24 })), c = (this.pen ??= a.getContext('2d', { willReadFrequently: true })); c.drawImage(src, 0, 0, 24, 24);
      const d = c.getImageData(0, 0, 24, 24).data, sum = Array.from({ length: 9 }, () => [0, 0, 0, 1e-6]);
      for (let y = 0; y < 24; y++) for (let x = 0; x < 24; x++) {
        const i = (y * 24 + x) * 4, p = [d[i], d[i + 1], d[i + 2]], hi = Math.max(...p), sat = (hi - Math.min(...p)) / 255, [along, near] = side ? [y, x] : [x, y], w = (.03 + sat ** 2 * 6) * (near / 24) ** 1.5;
        for (const [k, q] of [[Math.floor(along / 3), w], [8, .2 + sat]]) { for (let j = 0; j < 3; j++) sum[k][j] += p[j] * q; sum[k][3] += q; }
      }
      const up = ([r, g, b, n], floor) => { const p = [r, g, b].map((v) => v / n / 255), t = Math.max(...p, .02), m = clamp(floor + t * .7, 0, 1); return p.map((v) => m * (.12 + .88 * v / t)); };
      if (sum[8][0] + sum[8][1] + sum[8][2] > 1) this.light(up(sum[8], .5).map((v) => .45 + .55 * v), sum.slice(0, 8).map((q) => up(q, .35)));
    } catch (e) {}
  },
  // rgb = luce della vasca; bar = 8 colori lungo il bordo del video, da sinistra (o dall'alto)
  light(rgb, bar) { lightTo = rgb; stripTo = Float32Array.from((bar ?? Array(8).fill(rgb)).flat()); for (const v of views) v.wake(calm.matches ? 2500 : 0); }
};
})();
