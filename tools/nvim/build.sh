#!/usr/bin/env bash
# Compila Neovim para Android arm64 (API 28) con el NDK. Deja el binario y los parsers de tree-sitter en
# app/src/main/jniLibs/ y el runtime en app/src/main/assets/nvim/; sus sumas, en tools/nvim/SHA256SUMS.
#
#   tools/nvim/build.sh            # todo; las etapas ya hechas se saltan
#   tools/nvim/build.sh --clean    # desde cero
#
# Necesita: el NDK y el CMake (con ninja) del SDK de Android, gcc y make del sistema y red para bajar el
# código. Neovim genera parte de su código ejecutando Lua mientras compila, así que hay dos compilaciones:
#   1. host:   las dependencias y nlua0 para este PC (el generador de código);
#   2. android: LuaJIT (con su propio Makefile, que sabe compilar en cruzado), las demás dependencias con
#              cmake.deps y la toolchain del NDK, y nvim usando el nlua0 del PC (NLUA0_HOST_PRG).
set -euo pipefail

NVIM_VERSION=0.13.0
NVIM_SHA256=1f2ca24d1286b611400d6db83edf46d98d67c0a52fa67d17929d5af3436e55e3
API=28
ABI=arm64-v8a

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
NDK=${ANDROID_NDK:-$SDK/ndk/28.2.13676358}
CMAKE_DIR=${CMAKE_DIR:-$SDK/cmake/3.31.5/bin}
WORK=$ROOT/build/nvim-android
# Donde Gradle los empaqueta; las sumas, junto a este script.
JNILIBS=$ROOT/app/src/main/jniLibs/$ABI
ASSETS=$ROOT/app/src/main/assets/nvim
SUMS=$ROOT/tools/nvim/SHA256SUMS
SRC=$WORK/src/neovim-$NVIM_VERSION
JOBS=$(nproc)

export PATH=$CMAKE_DIR:$PATH
# Algunas dependencias declaran versiones mínimas de CMake muy antiguas.
export CMAKE_POLICY_VERSION_MINIMUM=3.5
TOOLCHAIN=$NDK/build/cmake/android.toolchain.cmake
NDK_BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin

for tool in cmake ninja gcc make curl setarch python3; do
  command -v "$tool" >/dev/null || { echo "Falta $tool" >&2; exit 1; }
done
[ -f "$TOOLCHAIN" ] || { echo "No encuentro el NDK en $NDK" >&2; exit 1; }

if [ "${1:-}" = "--clean" ]; then rm -rf "$WORK"; fi
mkdir -p "$WORK/src" "$JNILIBS" "$ASSETS"

stage() { echo; echo "=== $1"; }
done_stage() { touch "$WORK/.$1"; }
skip() { [ -f "$WORK/.$1" ] && echo "(ya hecho: $1)"; }

# --- Código de Neovim ---------------------------------------------------------------------------
stage "código de Neovim $NVIM_VERSION"
if ! skip source; then
  tarball=$WORK/neovim-$NVIM_VERSION.tar.gz
  [ -f "$tarball" ] || curl -sfL -o "$tarball" "https://github.com/neovim/neovim/archive/refs/tags/v$NVIM_VERSION.tar.gz"
  echo "$NVIM_SHA256  $tarball" | sha256sum -c -
  rm -rf "$SRC" && tar xzf "$tarball" -C "$WORK/src"
  # config.h graba esta ruta (solo la usan los tests de Neovim): sin ella el binario no depende de la
  # carpeta en que se compila.
  sed -i 's|^set(VTERM_TEST_FILE .*|set(VTERM_TEST_FILE vterm_test_output)|' "$SRC/CMakeLists.txt"
  grep -q '^set(VTERM_TEST_FILE vterm_test_output)' "$SRC/CMakeLists.txt"
  # Bionic guarda una sola locale para todas las categorías: el setlocale(LC_NUMERIC, "C") con que Neovim
  # asegura el punto decimal le quitaba el UTF-8 a todo (v:ctype "C", error en :checkhealth). En Android
  # sobra: los números usan siempre el punto.
  sed -i 's|^\(\s*\)setlocale(LC_NUMERIC, "C");$|#ifndef __ANDROID__\n\1setlocale(LC_NUMERIC, "C");\n#endif|' "$SRC/src/nvim/os/lang.c"
  calls=$(grep -c 'setlocale(LC_NUMERIC, "C");' "$SRC/src/nvim/os/lang.c")
  [ "$calls" -gt 0 ] && [ "$(grep -c '^#ifndef __ANDROID__$' "$SRC/src/nvim/os/lang.c")" = "$calls" ] ||
    { echo "No se pudo parchear lang.c" >&2; exit 1; }
  done_stage source
fi

# --- 1. Host: dependencias y nlua0 --------------------------------------------------------------
stage "host: dependencias"
if ! skip host-deps; then
  cmake -S "$SRC/cmake.deps" -B "$WORK/host-deps" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DUSE_BUNDLED_TS_PARSERS=OFF
  cmake --build "$WORK/host-deps" -j "$JOBS"
  done_stage host-deps
fi

stage "host: nlua0 (generador de código)"
if ! skip host-nlua0; then
  cmake -S "$SRC" -B "$WORK/host" -G Ninja -DCMAKE_BUILD_TYPE=Release -DDEPS_PREFIX="$WORK/host-deps/usr"
  cmake --build "$WORK/host" --target nlua0 -j "$JOBS"
  done_stage host-nlua0
fi
HOST_NLUA0=$(find "$WORK/host" -name '*nlua0.so' | head -1)
[ -n "$HOST_NLUA0" ] || { echo "Falta nlua0 del host" >&2; exit 1; }

# El código fuente de LuaJIT, el mismo para el host y para Android.
luajit_source() {
  local url sha tarball=$WORK/luajit.tar.gz
  url=$(awk '/^LUAJIT_URL/ {print $2}' "$SRC/cmake.deps/deps.txt")
  sha=$(awk '/^LUAJIT_SHA256/ {print $2}' "$SRC/cmake.deps/deps.txt")
  [ -f "$tarball" ] || curl -sfL -o "$tarball" "$url"
  echo "$sha  $tarball" | sha256sum -c - >/dev/null
  rm -rf "$1" && mkdir -p "$1" && tar xzf "$tarball" -C "$1" --strip-components=1
}

# Los generadores de Neovim recorren tablas de Lua, y LuaJIT siembra al azar el orden de las cadenas en
# cada ejecución: el binario saldría distinto cada vez. Este LuaJIT solo corre aquí, mientras se compila,
# así que se le quita el azar para que la compilación sea reproducible. El de Android lo conserva.
stage "host: LuaJIT determinista (generador)"
if ! skip host-luajit; then
  luajit_source "$WORK/host-luajit-src"
  make -C "$WORK/host-luajit-src" -j "$JOBS" CC=gcc BUILDMODE=static \
    XCFLAGS="-DLUAJIT_SECURITY_PRNG=0 -DLUAJIT_SECURITY_STRHASH=0 -DLUAJIT_SECURITY_STRID=0"
  done_stage host-luajit
fi
[ -x "$WORK/host-luajit-src/src/luajit" ] || { echo "Falta el luajit del host" >&2; exit 1; }
# Y sin direcciones al azar (ASLR): las tablas indexadas por objetos se ordenan por su dirección.
HOST_LUAJIT=$WORK/host-lua
printf '#!/bin/sh\nexec setarch "$(uname -m)" -R "%s" "$@"\n' "$WORK/host-luajit-src/src/luajit" > "$HOST_LUAJIT"
chmod +x "$HOST_LUAJIT"

# --- 2. Android: LuaJIT -------------------------------------------------------------------------
TPREFIX=$WORK/android-deps/usr
CC_ANDROID=$NDK_BIN/aarch64-linux-android$API-clang

stage "android: LuaJIT"
if ! skip android-luajit; then
  luajit_source "$WORK/luajit"
  # Método oficial de LuaJIT para Android: HOST_CC compila las herramientas que se ejecutan aquí.
  make -C "$WORK/luajit" -j "$JOBS" HOST_CC=gcc CROSS="$NDK_BIN/llvm-" \
    STATIC_CC="$CC_ANDROID" DYNAMIC_CC="$CC_ANDROID -fPIC" TARGET_LD="$CC_ANDROID" \
    TARGET_AR="$NDK_BIN/llvm-ar rcus" TARGET_STRIP="$NDK_BIN/llvm-strip" \
    TARGET_SYS=Linux BUILDMODE=static XCFLAGS="-DLUAJIT_ENABLE_GC64" \
    CFLAGS="-fPIC -Os -funwind-tables" amalg
  make -C "$WORK/luajit" install PREFIX="$TPREFIX" HOST_CC=gcc CROSS="$NDK_BIN/llvm-" \
    STATIC_CC="$CC_ANDROID" TARGET_STRIP="$NDK_BIN/llvm-strip" BUILDMODE=static
  rm -f "$TPREFIX"/lib/libluajit-5.1.so*  # solo la estática: va dentro de nvim
  done_stage android-luajit
fi

# --- 2. Android: las demás dependencias ---------------------------------------------------------
# Toolchain propia: fija ABI y API e incluye la del NDK. cmake.deps solo propaga CMAKE_TOOLCHAIN_FILE a
# cada dependencia, no ANDROID_ABI ni ANDROID_PLATFORM. Lo instalado en TPREFIX está fuera del sysroot del
# NDK: que CMake busque también ahí.
ANDROID_TOOLCHAIN=$WORK/android.toolchain.cmake
cat > "$ANDROID_TOOLCHAIN" <<CMAKE
set(ANDROID_ABI $ABI)
set(ANDROID_PLATFORM android-$API)
include("$TOOLCHAIN")
list(APPEND CMAKE_FIND_ROOT_PATH "$TPREFIX")
list(APPEND CMAKE_PREFIX_PATH "$TPREFIX")
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)
CMAKE
ANDROID_ARGS=(-DCMAKE_TOOLCHAIN_FILE="$ANDROID_TOOLCHAIN")

stage "android: dependencias"
if ! skip android-deps; then
  cmake -S "$SRC/cmake.deps" -B "$WORK/android-deps" -G Ninja -DCMAKE_BUILD_TYPE=MinSizeRel \
    "${ANDROID_ARGS[@]}" \
    -DUSE_BUNDLED_LUAJIT=OFF -DLUAJIT_INCLUDE_DIR="$TPREFIX/include/luajit-2.1" \
    -DLUAJIT_LIBRARY="$TPREFIX/lib/libluajit-5.1.a" \
    -DUSE_BUNDLED_GETTEXT=OFF -DUSE_BUNDLED_LIBICONV=OFF
  cmake --build "$WORK/android-deps" -j "$JOBS"
  done_stage android-deps
fi

# --- 1. Host: nvim, para generar la ayuda del runtime ---------------------------------------------
stage "host: nvim (genera la ayuda)"
if ! skip host-nvim; then
  cmake --build "$WORK/host" --target nvim_bin -j "$JOBS"
  done_stage host-nvim
fi

# --- 2. Android: nvim y runtime -----------------------------------------------------------------
STAGE=$WORK/stage
stage "android: nvim y runtime"
if ! skip android-nvim-runtime; then
  cmake -S "$SRC" -B "$WORK/android" -G Ninja -DCMAKE_BUILD_TYPE=MinSizeRel \
    "${ANDROID_ARGS[@]}" \
    -DDEPS_PREFIX="$TPREFIX" -DLUA_PRG="$HOST_LUAJIT" -DLUA_GEN_PRG="$HOST_LUAJIT" -DNLUA0_HOST_PRG="$HOST_NLUA0" \
    -DNVIM_HOST_PRG="$WORK/host/bin/nvim" -DENABLE_LIBINTL=OFF -DENABLE_TRANSLATIONS=OFF
  cmake --build "$WORK/android" --target nvim_bin nvim_runtime -j "$JOBS"
  rm -rf "$STAGE" && cmake --install "$WORK/android" --prefix "$STAGE" >/dev/null
  done_stage android-nvim-runtime
fi

# --- Resultado ----------------------------------------------------------------------------------
stage "resultado"
# Con nombre de biblioteca para que Android los instale como tales (y se puedan ejecutar o cargar):
# ver app/build.gradle.kts. Los parsers, libts_<lengua>.so; la app los enlaza en el runtime.
rm -f "$JNILIBS"/libnvim.so "$JNILIBS"/libts_*.so
"$NDK_BIN/llvm-strip" --strip-all -o "$JNILIBS/libnvim.so" "$STAGE/bin/nvim"
for parser in "$STAGE"/lib/nvim/parser/*.so; do
  "$NDK_BIN/llvm-strip" --strip-all -o "$JNILIBS/libts_$(basename "$parser")" "$parser"
done
python3 -I "$ROOT/tools/nvim/pack_runtime.py" "$STAGE/share/nvim/runtime" "$ASSETS/runtime.zip"
# La versión del runtime cambia con su contenido: la app lo extrae de nuevo solo si cambia.
echo "$NVIM_VERSION-$(sha256sum "$ASSETS/runtime.zip" | cut -c1-16)" > "$ASSETS/runtime.version"
( cd "$ROOT" && sha256sum app/src/main/jniLibs/$ABI/libnvim.so app/src/main/jniLibs/$ABI/libts_*.so \
    app/src/main/assets/nvim/runtime.zip ) > "$SUMS"
rm -f "$ROOT/tools/nvim/libnvim.so.sha256"
ls -l "$JNILIBS"/libnvim.so "$JNILIBS"/libts_*.so "$ASSETS"
cat "$ASSETS/runtime.version"
