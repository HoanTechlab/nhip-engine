#!/usr/bin/env bash
# Thực hiện ở máy đóng gói Linux x86-64. Không gọi trên Dot.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p local
scratch=$(mktemp -d local/dot-native.XXXXXX)
scratch=$(cd "$scratch" && pwd)
pgid=
cleanup_dot_build() {
  if [[ -n "$pgid" ]]; then docker rm -v "$pgid" >/dev/null; fi
  rm -rf -- "$scratch"
}
trap cleanup_dot_build EXIT
sourcefile=local/postgresql-18.7.tar.bz2
if [[ ! -f "$sourcefile" ]]; then
  curl -fsSL --retry 2 https://ftp.postgresql.org/pub/source/v18.7/postgresql-18.7.tar.bz2 -o "$sourcefile"
fi
echo "441dfae4280cae3e0425e5f876f80559fb0731c140f1aae22b3e5a54d0411bfd  $sourcefile" | sha256sum -c -
tar -xjf "$sourcefile" -C "$scratch"
out="$scratch/native"
mkdir -p "$out/pg/bin" "$out/pg/lib"
(
  cd "$scratch/postgresql-18.7"
  ./configure --without-icu --without-readline --without-zlib --disable-rpath --disable-nls --without-llvm CFLAGS=-O2
  make -s -j"${JOBS:-4}"
  make -s install DESTDIR="$scratch/installed"
  cp COPYRIGHT "$out/postgresql-COPYRIGHT"
)
pg="$scratch/installed/usr/local/pgsql"
cp "$pg"/bin/{initdb,postgres} "$out/pg/bin/"
cp -L "$pg/lib/"*.so "$pg/lib/libpq.so.5" "$out/pg/lib/"
cp -r "$pg/share" "$out/pg/"
# Không khởi động container, chỉ đọc tệp của ảnh đã ghim.
image=nats@sha256:558394a23dd3c36f2d3a64b51865fd09908010e80a542cea5e75c2af543ed62a
pgid=$(docker create --network none "$image")
docker cp "$pgid":/usr/local/bin/nats-server "$out/nats-server"
echo "c1a56aca1f0210120dd816a345a7da7561ad0adee9bcac59e1be5d7d111031f2  $out/nats-server" | sha256sum -c -
strip --strip-debug "$out/nats-server"
jlink --add-modules java.base,java.logging,java.sql,java.xml,java.management,java.net.http,java.naming,java.security.jgss,java.instrument,java.sql.rowset,java.desktop,jdk.crypto.ec,jdk.unsupported,jdk.management,jdk.net,jdk.charsets,jdk.zipfs \
  --strip-debug --compress=zip-6 --no-man-pages --no-header-files --output "$out/java"
cp /usr/share/common-licenses/Apache-2.0 "$out/nats-LICENSE"
test ! -e local/dot-native || { echo 'Thư mục local/dot-native đã tồn tại. Giữ nguyên bộ cũ.';exit 1; }
mv "$out" local/dot-native
