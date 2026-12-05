#!/bin/sh
# Buduje libredwg.a dla Androida (arm64-v8a, x86_64) i kopiuje nagłówki
# potrzebne mostowi JNI.
#
# Źródła: oficjalne repozytorium LibreDWG, przypięte do commitu. Wydania
# nocne (np. 0.14.8612, z którego budowaliśmy wcześniej) projekt po czasie
# usuwa, a commit zostaje — F-Droid i każdy, kto chce sprawdzić APK, dostaje
# dokładnie ten kod. Commit odpowiada 0.14.8612; wcześniejsze 0.14 czytały
# niektóre napisy poza ich końcem (śmieci w MTEXT).
#
# LIBREDWG_SRC wskazuje gotową kopię tego repozytorium (F-Droid podaje ją jako
# srclib); bez niej skrypt pobiera commit sam.
set -eu
COMMIT=${COMMIT:-76cf0d750d109b2a9931076cd94684b868ec7cbe}
VERSION=${VERSION:-0.14.8612}
NDK=${ANDROID_NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
WORK=${WORK:-$(mktemp -d)}
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$WORK"
if [ -n "${LIBREDWG_SRC:-}" ]; then
  SRC=$(cd "$LIBREDWG_SRC" && pwd)
else
  SRC="$WORK/libredwg"
  git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/LibreDWG/libredwg.git "$COMMIT"
  git -C "$SRC" checkout -q FETCH_HEAD
fi
if [ -d "$SRC/.git" ] && [ "$(git -C "$SRC" rev-parse HEAD)" != "$COMMIT" ]; then
  echo "LibreDWG: oczekiwany commit $COMMIT, jest $(git -C "$SRC" rev-parse HEAD)" >&2
  exit 1
fi
# Numer wersji zamiast `git describe` (płytka kopia nie ma tagów); bez
# autogen.sh, bo ten pobiera tagi i podmoduły z sieci, a JSON jest wyłączony.
echo "$VERSION" > "$SRC/.tarball-version"
echo "$VERSION" > "$SRC/.version"
(cd "$SRC" && autoreconf -fi -I m4 >/dev/null 2>&1)
for pair in aarch64:arm64-v8a x86_64:x86_64; do
  arch=${pair%%:*}; abi=${pair##*:}
  rm -rf "build-$arch" && mkdir -p "build-$arch" && cd "build-$arch"
  # Ścieżki katalogów budowania nie trafiają do biblioteki — ten sam wynik
  # niezależnie od tego, gdzie i kto buduje.
  CC=$TC/bin/${arch}-linux-android26-clang AR=$TC/bin/llvm-ar RANLIB=$TC/bin/llvm-ranlib \
    CFLAGS="-O2 -fPIC -ffile-prefix-map=$SRC=libredwg -ffile-prefix-map=$WORK=build -ffile-prefix-map=$NDK=/ndk" \
    "$SRC/configure" --host=${arch}-linux-android --disable-python --disable-bindings \
    --disable-docs --disable-json --enable-shared=no --enable-static=yes --enable-release -q
  make -j4 -C src -s
  cp src/.libs/libredwg.a "$HERE/src/main/cpp/libs/$abi/"
  cd ..
done
INC="$HERE/src/main/cpp/include"
cp "$SRC/include/dwg.h" "$INC/"
for h in bits.h codepages.h common.h logging.h out_dxf.h; do cp "$SRC/src/$h" "$INC/"; done
cp "build-aarch64/src/config.h" "$INC/config.h"
echo "LibreDWG $VERSION (git $COMMIT)" > "$HERE/src/main/cpp/libs/VERSION"
