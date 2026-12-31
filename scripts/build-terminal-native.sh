#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

agi_repo=$(cd "$(dirname "$0")/.." && pwd)
agi_ndk=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
if [[ -z "$agi_ndk" ]]; then
    printf '%s\n' '请设置 ANDROID_NDK_HOME，指向 gradle/libs.versions.toml 指定的 Android NDK。' >&2
    exit 64
fi
python3 - "$agi_ndk/source.properties" "$agi_repo/gradle/libs.versions.toml" <<'PY'
import pathlib, re, sys
properties = pathlib.Path(sys.argv[1])
catalog = pathlib.Path(sys.argv[2]).read_text()
version = re.search(r'^ndk\s*=\s*"([^"]+)"\s*$', catalog, re.MULTILINE)
if version is None:
    raise SystemExit('版本目录缺少 ndk 条目')
expected = version.group(1)
if not properties.is_file():
    raise SystemExit('无法读取 NDK source.properties：' + str(properties))
values = dict(line.split('=', 1) for line in properties.read_text().splitlines() if '=' in line)
revision = next((value.strip() for key, value in values.items() if key.strip() == 'Pkg.Revision'), '')
if revision != expected:
    raise SystemExit('此构建固定使用 NDK ' + expected + '，实际版本：' + (revision or '未知'))
PY
case $(uname -s) in
    Darwin) agi_host=darwin-x86_64 ;;
    Linux) agi_host=linux-x86_64 ;;
    *) printf '%s\n' '仅支持 macOS 或 Linux 构建主机。' >&2; exit 64 ;;
esac
agi_toolchain="$agi_ndk/toolchains/llvm/prebuilt/$agi_host/bin"
agi_sources=${AGI_NATIVE_SOURCES:-$agi_repo/.analysis/agi-native-sources}
agi_build=${AGI_NATIVE_BUILD:-$agi_repo/.analysis/agi-native-build}
agi_output="$agi_repo/app/src/main/jniLibs"
agi_api=34
trap 'printf "本地构建失败，请检查 %s 下的 configure.log / build.log。\n" "$agi_build" >&2' ERR
mkdir -p "$agi_sources" "$agi_build/tools" "$agi_output"
ln -sf "$agi_toolchain/llvm-readelf" "$agi_build/tools/readelf"
export PATH="$agi_build/tools:$PATH"
export PYTHONHASHSEED=1
export PYTHON=python3
export LC_ALL=C

fetch_source() {
    local name=$1 url=$2 digest=$3 directory=$4
    local archive="$agi_sources/$name.tar.gz"
    if [[ -f "$agi_sources/$name.tgz" ]]; then
        archive="$agi_sources/$name.tgz"
    fi
    if [[ ! -f "$archive" ]]; then
        if [[ -f "$agi_repo/app/src/main/assets/native-sources/$name.tgz" ]]; then
            cp "$agi_repo/app/src/main/assets/native-sources/$name.tgz" "$archive"
        else
            curl --fail --location --retry 3 "$url" -o "$archive.partial"
            mv "$archive.partial" "$archive"
        fi
    fi
    python3 - "$archive" "$digest" <<'PY'
import hashlib, pathlib, sys
actual = hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest()
if actual != sys.argv[2]:
    raise SystemExit('源码 SHA-256 不匹配：' + sys.argv[1])
PY
    if [[ ! -d "$agi_sources/$directory" ]]; then
        tar -xzf "$archive" -C "$agi_sources"
    fi
}

fetch_source proot https://github.com/termux/proot/archive/refs/tags/v5.1.107.92.tar.gz \
    a1b070f55ec32b78e5033621476533d7230eb110275fe0cc3ee79c4fb334cfaa proot-5.1.107.92
fetch_source talloc https://www.samba.org/ftp/talloc/talloc-2.4.3.tar.gz \
    dc46c40b9f46bb34dd97fe41f548b0e8b247b77a918576733c528e83abd854dd talloc-2.4.3
fetch_source shmem https://github.com/termux/libandroid-shmem/archive/refs/tags/v0.7.tar.gz \
    1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867 libandroid-shmem-0.7

agi_abi=arm64-v8a
agi_target=aarch64-linux-android
agi_cc="$agi_toolchain/$agi_target$agi_api-clang"
agi_abi_build="$agi_build/$agi_abi"
mkdir -p "$agi_abi_build" "$agi_output/$agi_abi"
printf '编译 PTY：%s\n' "$agi_abi"
"$agi_cc" -O2 -Wall -Wextra -Werror -fPIE -pie \
    -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now \
    -ffile-prefix-map="$agi_repo"=. \
    "$agi_repo/app/src/main/cpp/agi_pty.c" -o "$agi_output/$agi_abi/libagi_pty.so"
"$agi_toolchain/llvm-strip" "$agi_output/$agi_abi/libagi_pty.so"

agi_prefix="$agi_abi_build/prefix"
mkdir -p "$agi_prefix/include/sys" "$agi_prefix/lib"
# 在临时构建副本生成配置，固定源码缓存保持原样。
if [[ ! -d "$agi_abi_build/talloc" ]]; then
    cp -R "$agi_sources/talloc-2.4.3" "$agi_abi_build/talloc"
fi
cat > "$agi_abi_build/talloc/cross-answers.txt" <<'ANSWERS'
Checking uname sysname type: "Linux"
Checking uname machine type: "dontcare"
Checking uname release type: "dontcare"
Checking uname version type: "dontcare"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: OK
Checking for large file support without additional flags: OK
Checking for working strptime: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: OK
Checking getconf large file support flags work: OK
ANSWERS
(
    cd "$agi_abi_build/talloc"
    export CC="$agi_cc" AR="$agi_toolchain/llvm-ar"
    export CFLAGS="-O2 -fPIC -D__STDC_WANT_LIB_EXT1__=1 -ffile-prefix-map=$agi_repo=."
    ./configure --prefix="$agi_prefix" --disable-rpath --disable-python \
        --cross-compile --cross-answers=cross-answers.txt > configure.log 2>&1
    python3 buildtools/bin/waf build --targets=talloc > build.log 2>&1
    "$agi_toolchain/llvm-ar" rcs "$agi_prefix/lib/libtalloc.a" bin/default/talloc.c.*.o
    cp talloc.h "$agi_prefix/include/talloc.h"
)
mkdir -p "$agi_abi_build/shmem"
cp "$agi_sources/libandroid-shmem-0.7/shmem.c" "$agi_sources/libandroid-shmem-0.7/shm.h" "$agi_abi_build/shmem/"
patch -s -p1 -d "$agi_abi_build/shmem" < "$agi_repo/scripts/native/shmem-app-temp.patch"
"$agi_cc" -O2 -fPIC -std=c11 -ffile-prefix-map="$agi_repo"=. \
    -c "$agi_abi_build/shmem/shmem.c" -o "$agi_abi_build/shmem.o"
"$agi_toolchain/llvm-ar" rcs "$agi_prefix/lib/libandroid-shmem.a" "$agi_abi_build/shmem.o"
cp "$agi_sources/libandroid-shmem-0.7/shm.h" "$agi_prefix/include/sys/shm.h"
mkdir -p "$agi_abi_build/proot"
cp -R "$agi_sources/proot-5.1.107.92/." "$agi_abi_build/proot/"
patch -s -p1 -d "$agi_abi_build/proot" < "$agi_repo/scripts/native/proot-bionic-headers.patch"
(
    cd "$agi_abi_build/proot/src"
    agi_loader_address=$("$agi_cc" -E -dM -DNO_LIBC_HEADER arch.h | awk '$2 == "LOADER_ADDRESS" {print $3}')
    make -j4 \
        CC="$agi_cc" STRIP="$agi_toolchain/llvm-strip" \
        OBJCOPY="$agi_toolchain/llvm-objcopy" OBJDUMP="$agi_toolchain/llvm-objdump" \
        GIT=false HAS_LOADER_32BIT= PROOT_UNBUNDLE_LOADER=/dev/null PROOT_WITH_LIBANDROID_SHMEM=1 \
        CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -I$agi_prefix/include" \
        CFLAGS="-O2 -Wall -Wextra -fPIE -fno-stack-protector -ffile-prefix-map=$agi_repo=. -DWITH_LIBANDROID_SHMEM -DPROOT_UNBUNDLE_LOADER=\"\\\"/dev/null\\\"\" -DVERSION=\"\\\"5.1.107.92\\\"\"" \
        LDFLAGS="-pie -L$agi_prefix/lib -ltalloc -landroid-shmem -landroid -llog -Wl,-z,noexecstack,-z,max-page-size=16384,-z,relro,-z,now" \
        LOADER_LDFLAGS="-static -nostdlib -Wl,--build-id=none,-Ttext=$agi_loader_address,--rosegment,-z,noexecstack,-z,max-page-size=16384" \
        > build.log 2>&1
    cp proot "$agi_output/$agi_abi/libproot_exec.so"
    cp loader/loader "$agi_output/$agi_abi/libproot_loader.so"
    "$agi_toolchain/llvm-strip" "$agi_output/$agi_abi/libproot_exec.so" "$agi_output/$agi_abi/libproot_loader.so"
)
printf 'PRoot 与配对 loader 已生成：%s\n' "$agi_abi"

# 源码分发包从实际构建入口生成，避免 APK 内维护另一份脚本和补丁。
python3 - "$agi_repo" <<'PY'
import gzip, io, pathlib, tarfile, sys
root = pathlib.Path(sys.argv[1])
paths = [root / 'scripts/build-terminal-native.sh', root / 'app/src/main/cpp/agi_pty.c',
         root / 'gradle/libs.versions.toml']
paths += sorted((root / 'scripts/native').glob('*.patch'))
paths += [root / 'scripts/native/README.md']
destination = root / 'app/src/main/assets/native-sources/agi-native-build.tgz'
with destination.open('wb') as raw, gzip.GzipFile(filename='', mode='wb', fileobj=raw, mtime=0) as compressed:
    with tarfile.open(fileobj=compressed, mode='w') as archive:
        for path in paths:
            data = path.read_bytes()
            info = tarfile.TarInfo(str(path.relative_to(root)))
            info.size = len(data)
            info.mode = 0o755 if path.suffix == '.sh' else 0o644
            archive.addfile(info, io.BytesIO(data))
PY

python3 - "$agi_output" "$agi_toolchain/llvm-readelf" <<'PY'
import hashlib, pathlib, re, subprocess, sys
root = pathlib.Path(sys.argv[1])
for path in sorted(root.glob('*/*.so')):
    headers = subprocess.check_output([sys.argv[2], '-lW', str(path)], text=True)
    alignments = [int(line.split()[-1], 16) for line in headers.splitlines() if line.lstrip().startswith('LOAD')]
    if not alignments or min(alignments) < 16384:
        raise SystemExit('ELF 未满足 16 KiB 页对齐：' + str(path))
    dynamic = subprocess.check_output([sys.argv[2], '-d', str(path)], text=True)
    libraries = re.findall(r'Shared library: \[(.+?)\]', dynamic)
    if set(libraries) - {'libc.so', 'libdl.so', 'libm.so', 'libandroid.so', 'liblog.so'}:
        raise SystemExit('ELF 存在未打包的动态依赖：' + str(path))
    print(hashlib.sha256(path.read_bytes()).hexdigest(), path.relative_to(root))
PY
