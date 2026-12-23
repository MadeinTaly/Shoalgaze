#!/usr/bin/env bash
# Clona e configura i sorgenti terze-parti del modulo nativo (libusb + libuvc),
# NON versionati nel repo (vedi .gitignore). Idempotente: fa solo cio' che manca.
# Funziona su Linux e su Windows (git-bash). Richiesto prima della prima build
# (build.sh lo invoca da solo se le directory mancano).
set -euo pipefail
cd "$(dirname "$0")"

if [[ ! -d libusb ]]; then
  echo ">> clone libusb"
  git clone --depth 1 https://github.com/libusb/libusb
fi
if [[ ! -d libuvc ]]; then
  echo ">> clone libuvc"
  git clone --depth 1 https://github.com/libuvc/libuvc
fi

# Runtime NPU Rockchip per l'inseguimento. Versione legata a quella del toolkit che ha
# convertito assets/vit.rknn: non aggiornarne una sola.
RKNN=https://raw.githubusercontent.com/airockchip/rknn-toolkit2/v2.3.2/rknpu2/runtime/Android/librknn_api
if [[ ! -f rknn/rknn_api.h || ! -f app/src/main/jniLibs/arm64-v8a/librknnrt.so ]]; then
  echo ">> scarica runtime NPU (librknnrt 2.3.2)"
  mkdir -p rknn app/src/main/jniLibs/arm64-v8a
  curl -fsSL -o rknn/rknn_api.h "$RKNN/include/rknn_api.h"
  curl -fsSL -o app/src/main/jniLibs/arm64-v8a/librknnrt.so "$RKNN/arm64-v8a/librknnrt.so"
fi

# libusb: version_describe.h e' generato dal build autotools/cmake upstream;
# per il nostro build CMake basta la define vuota (core.c la include).
if [[ ! -f libusb/libusb/version_describe.h ]]; then
  echo ">> genera libusb/libusb/version_describe.h"
  echo '#define LIBUSB_DESCRIBE ""' > libusb/libusb/version_describe.h
fi

# libuvc: config header normalmente generato da CMake upstream. Versione letta
# dal CMakeLists di libuvc; LIBUVC_HAS_JPEG NON definito (la cam e' solo YUYV,
# il JPEG lo fa Android con YuvImage).
if [[ ! -f libuvc/include/libuvc/libuvc_config.h ]]; then
  echo ">> genera libuvc/include/libuvc/libuvc_config.h"
  VER="$(sed -nE 's/.*VERSION[[:space:]]+([0-9]+\.[0-9]+\.[0-9]+).*/\1/p' libuvc/CMakeLists.txt | head -1)"
  VER="${VER:-0.0.7}"
  MAJ="${VER%%.*}"; REST="${VER#*.}"; MIN="${REST%%.*}"; PAT="${VER##*.}"
  cat > libuvc/include/libuvc/libuvc_config.h <<EOF
#ifndef LIBUVC_CONFIG_H
#define LIBUVC_CONFIG_H

#define LIBUVC_VERSION_MAJOR $MAJ
#define LIBUVC_VERSION_MINOR $MIN
#define LIBUVC_VERSION_PATCH $PAT
#define LIBUVC_VERSION_STR "$VER"
#define LIBUVC_VERSION_INT (($MAJ << 16) | ($MIN << 8) | ($PAT))

#define LIBUVC_VERSION_GTE(major, minor, patch)                         \\
  (LIBUVC_VERSION_INT >= (((major) << 16) | ((minor) << 8) | (patch)))

/* niente LIBUVC_HAS_JPEG: cam solo YUYV, JPEG via YuvImage Android */

#endif // !def(LIBUVC_CONFIG_H)
EOF
fi

# PATCH OBBLIGATORIA: libuvc usa timeout=0 (INFINITO)
# su libusb_control_transfer; su USB instabile un SET PTZ pianta il thread
# ptz-sender (video vivo, cam ferma). Forza 1000 ms.
if grep -qE '^    0\);$' libuvc/src/ctrl-gen.c; then
  N="$(grep -cE '^    0\);$' libuvc/src/ctrl-gen.c)"
  sed -i -E 's/^    0\);$/    1000);/' libuvc/src/ctrl-gen.c
  echo ">> patch timeout control transfer 0->1000ms in ctrl-gen.c ($N occorrenze)"
fi

# PATCH OBBLIGATORIA: un transfer USB fallito per libuvc e' perso per sempre: a ogni errore di linea un buffer in
# meno, il video rallenta e poi si ferma. Qui torna in coda, e si contano (uvc_xfer_errors).
if ! grep -q uvc_xfer_errors libuvc/src/stream.c; then
  sed -i -E -e '/^  case LIBUSB_TRANSFER_ERROR:$/d' \
    -e 's/^  case LIBUSB_TRANSFER_TIMED_OUT:$/  case LIBUSB_TRANSFER_ERROR: uvc_xfer_errors++;\n&/' \
    -e 's/^void LIBUSB_CALL _uvc_stream_callback\(struct libusb_transfer \*transfer\) \{$/volatile int uvc_xfer_errors = 0;\n&/' libuvc/src/stream.c
  [[ "$(grep -c uvc_xfer_errors libuvc/src/stream.c)" == 2 ]] || { echo "patch transfer USB non applicata: libuvc e' cambiata" >&2; exit 1; }
  echo ">> patch transfer USB falliti in stream.c"
fi

echo ">> setup nativo OK (libusb + libuvc pronti per il build CMake)"
