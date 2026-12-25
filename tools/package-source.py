#!/usr/bin/env python3
"""只打包可重建的项目文件，排除设备、用户签名、私有配置、日志和本机工具缓存。"""
from hashlib import sha256
from pathlib import Path
import re
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED

ROOT = Path(__file__).resolve().parents[1]
SINGLE_FILES = (
    ".gitignore", "README.md", "CHANGELOG.md", "LICENSE", "update.json", "settings.gradle", "build.gradle", "gradle.properties",
    "gradlew", "gradlew.bat", "app/build.gradle",
)
FOLDERS = ("app/src", "gradle/wrapper", "tools", "core", "docs")
IGNORE = {".DS_Store", "local.properties", ".env", "Thumbs.db"}
SKIP_SUFFIX = {".apk", ".jks", ".keystore", ".p12", ".pyc", ".log", ".pem", ".key"}


def project_version():
    """从 Android 构建脚本读取版本，防止源码包名称和 APK 版本各自漂移。"""
    build = (ROOT / "app/build.gradle").read_text(encoding="utf-8")
    version = re.search(r"""(?m)^\s*versionName\s+['"](\d+\.\d+\.\d+)['"]""", build)
    if not version:
        raise ValueError("请检查 Android 版本号")
    return version.group(1)


def project_files():
    """只选择工程的固定入口及源码目录，禁止跟随符号链接。"""
    files = [ROOT / name for name in SINGLE_FILES]
    for folder in FOLDERS:
        files.extend(sorted((ROOT / folder).rglob("*")))
    for item in files:
        if item.is_symlink():
            raise ValueError(f"源码包不能包含符号链接 {item.name}")
        if not item.is_file() or item.name in IGNORE or item.suffix.lower() in SKIP_SUFFIX:
            continue
        if any(part in ("__pycache__", ".git", "build") for part in item.relative_to(ROOT).parts):
            continue
        yield item


def package():
    """生成支持覆盖验证的独立工程压缩包，完成后再校验每个归档条目。"""
    out = ROOT / "output"
    out.mkdir(exist_ok=True)
    base = f"Zheyue-{project_version()}"
    archive = out / f"{base}-source.zip"
    with ZipFile(archive, "w", compression=ZIP_DEFLATED, compresslevel=6) as bundle:
        for path in project_files():
            target = "zheyue/" + path.relative_to(ROOT).as_posix()
            method = ZIP_STORED if path.suffix in (".zip", ".png", ".jar") else ZIP_DEFLATED
            bundle.write(path, target, compress_type=method)
    with ZipFile(archive) as check:
        if check.testzip() is not None:
            raise ValueError("源码归档校验失败")
        required = {"zheyue/" + name for name in SINGLE_FILES}
        required.update({"zheyue/app/src/main/jniLibs/arm64-v8a/libmihomo.so",
                         "zheyue/app/src/main/assets/Country.mmdb", "zheyue/docs/verification.md"})
        if not required.issubset(check.namelist()):
            raise ValueError("源码归档缺少构建入口或原生组件")
        print(len(check.namelist()), "个文件")
    # 只关联当前版本的预览，避免把旧界面文件列为新版交付内容。
    deliverables = [out / f"{base}-arm64.apk", archive, out / f"折跃预览-{project_version()}.html",
                    out / "latency" / f"mi8se-{project_version()}.png"]
    hashes = [f"{sha256(path.read_bytes()).hexdigest()}  {path.relative_to(out)}\n" for path in deliverables if path.is_file()]
    (out / "SHA256SUMS").write_text("".join(hashes),encoding="utf-8")
    print("".join(hashes))


if __name__ == "__main__":
    package()
