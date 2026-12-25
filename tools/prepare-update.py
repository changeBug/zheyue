#!/usr/bin/env python3
"""用已签名的个人版 APK 和版本日志生成清单，默认要求匿名回读完全相同的发行版附件。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
REPO = "https://github.com/changeBug/zheyue"


def metadata(apk):
    """从安装包读取真实的包名、版本和目标架构，拒绝调试包。"""
    sdk = Path(os.getenv("ANDROID_HOME", str(Path.home() / "Library/Android/sdk")))
    tools = sdk / "build-tools" / os.getenv("ANDROID_BUILD_TOOLS", "36.0.0")
    info = subprocess.check_output([tools / "aapt", "dump", "badging", apk], text=True)
    match = re.search(r"package: name='dev.zheyue' versionCode='([0-9]+)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'", info)
    if not match or "application-debuggable" in info or "native-code: 'arm64-v8a'" not in info:
        raise ValueError("仅接受折跃 arm64 个人版")
    code, version = match.groups()
    if apk.name != f"Zheyue-{version}-arm64.apk":
        raise ValueError("安装包文件名与版本不匹配")
    return int(code), version


def notes(version):
    """从匹配版本章节抽取独立功能条目，格式错误时阻止发布。"""
    log = (ROOT / "CHANGELOG.md").read_text()
    parts = re.split(r"^## " + re.escape(version) + r" .*\n", log, flags=re.M)
    if len(parts) != 2:
        raise ValueError("更新日志需要唯一的同版本章节")
    items = re.findall(r"^- (.+)$", parts[1].split("\n## ")[0], flags=re.M)
    if not 1 <= len(items) <= 8 or any(len(i) > 120 for i in items):
        raise ValueError("需要 1 到 8 条更新说明，每条不超过 120 字")
    return items


def check_public(url, apk):
    """独立下载公开文件并逐块对比，拒绝登录页、部分内容和重定向降级。"""
    with urllib.request.urlopen(url, timeout=60) as remote, apk.open("rb") as local:
        if remote.status != 200 or not remote.url.startswith("https://"):
            raise ValueError("请检查发行版附件的匿名下载地址")
        while True:
            chunk = remote.read(65536)
            if chunk != local.read(65536):
                raise ValueError("线上文件与本地 APK 不一致")
            if not chunk:
                break


def main():
    """先核对安装包，再生成正式清单。预览只输出到终端。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--preview", action="store_true")
    args = parser.parse_args()
    apk = args.apk.resolve()
    code, version = metadata(apk)
    subprocess.run([sys.executable, ROOT / "tools/check-apk.py", apk], check=True, stdout=sys.stderr)
    payload = dict(schema=1, packageName="dev.zheyue", versionCode=code, versionName=version,
                   size=apk.stat().st_size, sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                   source="release", notes=notes(version))
    result = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"
    if not args.preview:
        check_public(f"{REPO}/releases/download/v{version}/{apk.name}", apk)
        dest = ROOT / "update.json"
        if dest.exists() and json.loads(dest.read_text())["versionCode"] >= code:
            raise ValueError("versionCode 必须高于现有发布版本")
        (ROOT / "update.json.tmp").write_text(result)
        (ROOT / "update.json.tmp").replace(dest)
    print(result, end="")


if __name__ == "__main__":
    main()
