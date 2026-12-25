#!/bin/sh
# 从固定版本源码构建能接收 VpnService 文件描述符的 Mihomo arm64 内核。
set -eu
cd "$(dirname "$0")/.."
root=$PWD
version=$(sed -n "s/^mihomo=//p" core/versions.properties)
checksum=$(sed -n "s/^sourceSha256=//p" core/versions.properties)
archive="core/mihomo-v$version-source.zip"
mkdir -p .tools app/src/main/jniLibs/arm64-v8a
if [ ! -s "$archive" ]; then
    archive=".tools/mihomo-v$version-source.zip"
    curl -fsSL --retry 3 "https://codeload.github.com/MetaCubeX/mihomo/zip/refs/tags/v$version" -o "$archive"
fi
echo "$checksum  $archive" | shasum -a 256 -c -
unzip -oq "$archive" -d .tools
if [ -x "$root/.tools/go/bin/go" ]; then
    PATH="$root/.tools/go/bin:$PATH"
fi
export GOCACHE="$root/.tools/gocache" GOPATH="$root/.tools/gopath" GOTOOLCHAIN=local
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}"
compiler=$(find "$ndk/toolchains/llvm/prebuilt" -name aarch64-linux-android26-clang | head -1)
test -x "$compiler"
export CGO_ENABLED=1 GOARCH=arm64 GOOS=android CC="$compiler"
cd ".tools/mihomo-$version"
# VPN 的按应用路由已由 VpnService.Builder 设置。只复用上游 cmfa 的 TUN 分支，
# 保持主程序的安全路径检查与本地模式更新 API，避免 CLI 尝试访问系统包数据库。
python3 - <<'PY'
from pathlib import Path
import json
src = Path("listener/sing_tun/server_notandroid.go")
dst = Path("../vpnservice.go")
body = src.read_text()
assert body.startswith("//go:build !android || cmfa")
dst.write_text(body.replace("//go:build !android || cmfa", "//go:build android && !cmfa", 1)
               .replace("func (l *Listener) buildAndroidRules", "// Android 已由 VpnService.Builder 设置应用过滤。\nfunc (l *Listener) buildAndroidRules"))
# Fake-IP 会使内核把目标地址改回域名，向私有控制器保留系统原始地址，供 Android 按连接查询应用名。
original = Path("constant/metadata.go")
metadata = Path("../metadata.go")
old = 'RawDstAddr net.Addr `json:"-"`'
new = 'RawDstAddr net.Addr `json:"vpnTarget,omitempty"`'
assert original.read_text().count(old) == 1
metadata.write_text(original.read_text().replace(old,new))
Path("../overlay.json").write_text(json.dumps({"Replace": {
    str(src.with_name("server_android.go").resolve()): str(dst.resolve()),
    str(original.resolve()): str(metadata.resolve())
}}))
PY
go build -p 4 -mod=readonly -overlay=../overlay.json -tags with_gvisor -trimpath \
    -ldflags="-X github.com/metacubex/mihomo/constant.Version=v$version -w -s -buildid= -extldflags=-Wl,-z,max-page-size=16384" \
    -o "$root/.tools/mihomo-vpn" .
cp "$root/.tools/mihomo-vpn" "$root/app/src/main/jniLibs/arm64-v8a/libmihomo.so"
shasum -a 256 "$root/app/src/main/jniLibs/arm64-v8a/libmihomo.so"
