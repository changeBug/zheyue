#!/usr/bin/env python3
"""离线核验个人版原生库、核心地区库和 APK 签名。不读取或处理用户订阅。"""
from hashlib import sha256
from pathlib import Path
from struct import unpack_from
from zipfile import ZipFile
import os
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
ARM64 = "lib/arm64-v8a/"
PAGE_SIZE = 16384


def verify_segments(data: bytes, name: str) -> None:
    """逐个检查 AArch64 ELF 加载段的对齐值和文件偏移。"""
    if data[:6] != b"\x7fELF\x02\x01" or unpack_from("<H", data, 18)[0] != 183:
        raise ValueError(f"{name} 不是小端 AArch64 ELF")
    offset = unpack_from("<Q", data, 32)[0]
    size, count = unpack_from("<HH", data, 54)
    alignments = []
    for i in range(count):
        kind, _, position, vaddr, _, _, _, align = unpack_from("<II6Q", data, offset + i * size)
        if kind != 1:
            continue
        if align < PAGE_SIZE or (vaddr - position) % PAGE_SIZE != 0:
            raise ValueError(f"{name} 的加载段 {i} 不满足 16 KB 对齐")
        alignments.append(align)
    if not alignments:
        raise ValueError(f"{name} 未找到可加载段")
    print(f"{name}  {len(alignments)} 段  最小对齐 {min(alignments)} 字节")


def verify_apk(path: Path) -> None:
    """核对签名、ABI、可执行内核和随包数据库，并显示安装包摘要。"""
    sdk = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Library/Android/sdk")))
    signer = sdk / "build-tools" / os.environ.get("ANDROID_BUILD_TOOLS", "36.0.0") / "apksigner"
    subprocess.run([signer, "verify", "--verbose", str(path)], check=True)
    versions = dict(line.split("=", 1) for line in (ROOT / "core/versions.properties").read_text().splitlines() if "=" in line)
    with ZipFile(path) as apk:
        libraries = {p for p in apk.namelist() if p.startswith("lib/") and p.endswith(".so")}
        if not {ARM64 + "liblauncher.so", ARM64 + "libmihomo.so"}.issubset(libraries):
            raise ValueError("缺少启动器或内核")
        for name in sorted(libraries):
            if not name.startswith(ARM64):
                raise ValueError(f"出现未验证的 ABI 目录 {name}")
            verify_segments(apk.read(name), name)
        if sha256(apk.read("assets/Country.mmdb")).hexdigest() != versions["geoSha256"]:
            raise ValueError("IP 地区库摘要不匹配")
        core = ROOT / "app/src/main/jniLibs/arm64-v8a/libmihomo.so"
        if sha256(apk.read(ARM64 + core.name)).digest() != sha256(core.read_bytes()).digest():
            raise ValueError("内核与工程内置文件不一致")
        if sha256(core.read_bytes()).hexdigest() != versions["bundledCoreSha256"]:
            raise ValueError("内核与锁定版本的摘要不同，若为主动重编请先复测并更新版本记录")
        source = ROOT / "core" / f"mihomo-v{versions['mihomo']}-source.zip"
        if sha256(source.read_bytes()).hexdigest() != versions["sourceSha256"]:
            raise ValueError("随附的上游源码摘要不匹配")
    print("SHA-256", sha256(path.read_bytes()).hexdigest(), path.name)


if __name__ == "__main__":
    verify_apk(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "app/build/outputs/apk/personal/app-personal.apk")
