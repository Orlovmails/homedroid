#!/usr/bin/env bash
# Cross-compiles a small toybox into app/src/main/jniLibs/<abi>/libtoybox.so.
#
# Android 5 and 6 ship toolbox without head, stat, cut, sha256sum, nsenter, unshare, chroot, find,
# printf, tr and friends, with a mount that has no rprivate or rbind and a chcon without -h; the
# root scripts (USB disks, chroot) need them. Root.kt, through RootToolsCore.kt, links the commands
# below to this binary in a root-owned folder and puts it on the root shell's PATH (homedroid5.1
# port). Only the commands listed in TOYS are built in.
set -euo pipefail

TOYBOX_VERSION="${TOYBOX_VERSION:-0.8.15}"
TOYBOX_SHA256="${TOYBOX_SHA256:-44e2bab43dfe2c171743297631ce558c6d9ed38b87a66fd751cef617574b375e}"
# Linked against the phone's own libc: the NDK's static libc.a needs kernel 4.14 (MADV_WIPEONFORK)
# and aborts on Android 5 kernels. compat/toybox_compat.c fills in the calls API 21 lacks.
API="${API:-21}"

# Keep in step with RootToolsCore.TOOLS (plus toybox itself, which needs no config).
TOYS="basename chcon chmod chroot cut dirname find grep head kill mount nsenter printf readlink sha256sum stat tr umount unshare wc which"

here="$(cd "$(dirname "$0")" && pwd)"
work="$here/.work"
out="$(dirname "$here")/app/src/main/jniLibs"

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
[[ -d "$ndk" ]] || { echo "Android NDK not found; set ANDROID_NDK_HOME" >&2; exit 1; }
tc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"

if (($#)); then abis=("$@"); else abis=(arm64-v8a armeabi-v7a); fi

mkdir -p "$work"
cd "$work"
tarball="toybox-$TOYBOX_VERSION.tar.gz"
if [[ ! -f "$tarball" ]] || ! echo "$TOYBOX_SHA256  $tarball" | sha256sum -c --quiet 2>/dev/null; then
  curl -fsSL --retry 2 --max-time 120 -o "$tarball" "https://landley.net/toybox/downloads/$tarball"
fi
echo "$TOYBOX_SHA256  $tarball" | sha256sum -c --quiet

for abi in "${abis[@]}"; do
  case $abi in
    arm64-v8a)   triple=aarch64-linux-android ;;
    armeabi-v7a) triple=armv7a-linux-androideabi ;;
    x86_64)      triple=x86_64-linux-android ;;
    *) echo "unsupported ABI: $abi" >&2; exit 1 ;;
  esac
  echo "==> toybox ($abi)"
  src="toybox-build-$abi"
  rm -rf "$src" && mkdir "$src" && tar -xzf "$tarball" -C "$src" --strip-components=1
  (
    cd "$src"
    cfg=mini.config
    : > "$cfg"
    for t in $TOYS; do echo "CONFIG_$(echo "$t" | tr a-z A-Z)=y" >> "$cfg"; done
    # sha256sum from toybox's own code, not a libcrypto the NDK doesn't have.
    echo "CONFIG_TOYBOX_LIBCRYPTO=n" >> "$cfg"
    # chcon needs SELinux support; compat/selinux/selinux.h stands in for the libselinux the NDK lacks.
    echo "CONFIG_TOYBOX_SELINUX=y" >> "$cfg"
    echo "CONFIG_TOYBOX_HELP=y" >> "$cfg"
    make allnoconfig KCONFIG_ALLCONFIG="$cfg" >/dev/null
    for t in $TOYS; do
      grep -q "^CONFIG_$(echo "$t" | tr a-z A-Z)=y" .config || { echo "toybox config lacks $t" >&2; exit 1; }
    done
    CC="$tc/$triple$API-clang" HOSTCC=cc NOSTRIP=1 \
      CFLAGS="-Os -ffunction-sections -fdata-sections -I$here/compat -include $here/compat/toybox_compat.c" \
      LDFLAGS="-Wl,--gc-sections -Wl,--hash-style=both -Wl,-z,max-page-size=16384" \
      make toybox >/dev/null
    mkdir -p "$out/$abi"
    rm -f "$out/$abi/libtoybox.so"
    "$tc/llvm-strip" toybox -o "$out/$abi/libtoybox.so"
    # The Android 5 linker would print warnings about these on every run, into what scripts parse.
    chmod 755 "$out/$abi/libtoybox.so"
    python3 "$here/elf-clean.py" "$out/$abi/libtoybox.so"
  )
done
ls -l "$out"/*/libtoybox.so
