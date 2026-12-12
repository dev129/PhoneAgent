#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/arm64-v8a/libllamaserver.so: llama.cpp's llama-server as one static
# arm64 Linux binary (musl), which Android can run as a child process from the app's native lib dir.
# Needs: git, cmake, ninja, python3 with `pip install ziglang==0.13.0`, llvm-strip (or zig's).
# Tuned for Snapdragon 865 class chips (Cortex-A76/A77: dotprod + fp16, no i8mm), and runs on any newer arm64 phone.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
COMMIT="${LLAMA_COMMIT:-e3473aa}"
WORK="${WORK:-/tmp/llama-build}"
ZIG="$(python3 -c 'import ziglang,os;print(os.path.join(os.path.dirname(ziglang.__file__),"zig"))')"

mkdir -p "$WORK/bin"
for t in cc:cc cxx:c++; do
  n=${t%%:*}; c=${t##*:}
  printf '#!/bin/sh\nexec "%s" %s -target aarch64-linux-musl -mcpu=cortex_a76 "$@"\n' "$ZIG" "$c" > "$WORK/bin/z$n"
done
printf '#!/bin/sh\nexec "%s" ar "$@"\n' "$ZIG" > "$WORK/bin/zar"
printf '#!/bin/sh\nexec "%s" ranlib "$@"\n' "$ZIG" > "$WORK/bin/zranlib"
chmod +x "$WORK/bin/"*

[ -d "$WORK/llama.cpp" ] || git clone https://github.com/ggml-org/llama.cpp "$WORK/llama.cpp"
git -C "$WORK/llama.cpp" checkout -q "$COMMIT"

cmake -S "$WORK/llama.cpp" -B "$WORK/build" -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64 \
  -DCMAKE_C_COMPILER="$WORK/bin/zcc" -DCMAKE_CXX_COMPILER="$WORK/bin/zcxx" \
  -DCMAKE_AR="$WORK/bin/zar" -DCMAKE_RANLIB="$WORK/bin/zranlib" \
  -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH= -DGGML_OPENMP=OFF \
  -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_CONNECT=OFF -DLLAMA_BUILD_APP=OFF \
  -DCMAKE_EXE_LINKER_FLAGS="-static"
ninja -C "$WORK/build" llama-server
mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
llvm-strip -o "$ROOT/app/src/main/jniLibs/arm64-v8a/libllamaserver.so" "$WORK/build/bin/llama-server"
echo "built $(sha256sum "$ROOT/app/src/main/jniLibs/arm64-v8a/libllamaserver.so")"
