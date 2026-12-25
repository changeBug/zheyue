#!/usr/bin/env python3
"""本机签名并发布折跃。默认只检查和打包，显式发布时最后一步才推送手机清单。"""
import argparse
import base64
import fcntl
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import urllib.request
from runpy import run_path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "output"
REPO = "changeBug/zheyue"
WEB = f"https://github.com/{REPO}"
API = f"https://api.github.com/repos/{REPO}"
# 公开证书摘要只用于校验，不包含签名密钥。
CERT = "1fffbc4584f5b8d3826dd797e041cb48d90a3ed1d111d9d20342f31c9a379691"
prepare = run_path(str(ROOT / "tools/prepare-update.py"))


def require(ok, reason):
    """发布前置条件在 Python 优化模式下也必须执行。"""
    if not ok:
        raise RuntimeError(reason)


def run(*args, capture=False, timeout=600):
    """以独立参数执行命令，避免把版本说明拼入 shell，错误直接中止。"""
    result = subprocess.run(args, cwd=ROOT, check=True, text=True, timeout=timeout,
                            stdout=subprocess.PIPE if capture else None)
    return result.stdout.strip() if capture else None


def git(*args):
    """读取当前工作区或已指定远端的信息。"""
    return run("git", *args, capture=True, timeout=120)


def versions():
    """使用与 Android 构建相同的版本号，拒绝只更新其中一项。"""
    text = (ROOT / "app/build.gradle").read_text()
    version = re.search(r"""(?m)^\s*versionName ['"](\d+\.\d+\.\d+)['"]""", text)[1]
    code = int(re.search(r"(?m)^\s*versionCode (\d+)", text)[1])
    return version, code


def validate_version(old, version, code):
    """手机端要求版本名和编号均严格递增，重复调用只允许已发布的同一版本。"""
    if (version, code) == (old["versionName"], old["versionCode"]):
        return False
    require(code > old["versionCode"] and tuple(map(int, version.split("."))) >
            tuple(map(int, old["versionName"].split("."))), "版本名和 versionCode 都要递增")
    return True


def verify_input(commit):
    """仅从干净的 main 发布，禁止把本地草稿、签名或配置文件混入标签。"""
    require(git("branch", "--show-current") == "main" and git("rev-parse", "HEAD") == commit,
            "请先切回待发布的 main 提交")
    require(not git("status", "--porcelain"), "工作区有改动，请先审核并提交")
    for entry in git("ls-files").splitlines():
        p = Path(entry)
        require(not (p.name.startswith(".env") or p.name in {"local.properties", "key.properties"}
                     or p.suffix.lower() in {".jks", ".keystore", ".p12", ".pem", ".key", ".apk", ".log"}
                     or p.parts[0] in {"output", ".tools"}), f"禁止发布本地文件 {entry}")
    require(git("remote", "get-url", "--push", "github") in
            {WEB + ".git", WEB, f"git@github.com:{REPO}.git"}, "请核对 GitHub 远端")


def verify_apk(apk, version, code):
    """沿用项目现有的签名、ABI、内核和地区库校验，生成应用与 Release 共用的信息。"""
    info = json.loads(run(sys.executable, "tools/prepare-update.py", apk, "--preview", capture=True))
    require((info["versionName"], info["versionCode"]) == (version, code), "版本与 APK 不一致")
    sdk = Path(os.getenv("ANDROID_HOME", str(Path.home() / "Library/Android/sdk")))
    signer = sdk / "build-tools" / os.getenv("ANDROID_BUILD_TOOLS", "36.0.0") / "apksigner"
    certs = run(signer, "verify", "--print-certs", apk, capture=True)
    require(re.findall(r"Signer #\d+ certificate SHA-256 digest: ([a-f0-9]+)", certs) == [CERT],
            "签名与已发布的折跃不同，停止上传")
    return info


def build(version, code, offline):
    """自动测试和构建只使用本机工具，不运行设备测试或安装 APK。"""
    run(sys.executable, "tools/test_release.py")
    args = ["./gradlew", "-I", "tools/mirrors.gradle", "--console=plain", "--quiet"]
    if offline:
        args.append("--offline")
    run(*args, "testDebugUnitTest", "testPersonalUnitTest", "lintDebug", "lintPersonal",
        "assemblePersonal", "assembleDebugAndroidTest", timeout=1800)
    apk = OUT / f"Zheyue-{version}-arm64.apk"
    stamp = OUT / f"release-{version}.json"
    if stamp.exists():
        require(not apk.exists() or apk.read_bytes()==(ROOT / "app/build/outputs/apk/personal/app-personal.apk").read_bytes(),
                "已有发布任务，请用 --publish 恢复或使用新版本号")
    shutil.copy2(ROOT / "app/build/outputs/apk/personal/app-personal.apk", apk)
    return apk, verify_apk(apk, version, code)


def release_info(tag):
    """按精确标签查找草稿及正式版。网络错误不能作为创建新版本的依据。"""
    rows = json.loads(run("gh", "api", f"repos/{REPO}/releases?per_page=100", capture=True))
    return next((item for item in rows if item["tag_name"] == tag), None)


def check_asset(item, apk, info):
    """不覆盖已有同名附件。中断后重跑仅复用已验证的相同文件。"""
    files = [x for x in item["assets"] if x["name"] == apk.name]
    require(len(files) == 1 and files[0]["state"] == "uploaded" and
            files[0]["size"] == info["size"] and files[0]["digest"] == "sha256:" + info["sha256"],
            "远端附件缺失、未完成或摘要不一致，已停止且不会覆盖")


def upload(tag, apk, info):
    """创建草稿并补传缺失的附件，先核验 GitHub 摘要再公开。"""
    notes = "## 本次更新\n\n" + "\n".join("- " + note for note in info["notes"])
    notes += "\n\n适用于 Android 8.0 及以上 arm64 设备。覆盖安装会保留配置，VPN 会短暂断开。"
    notes += "\n\nAPK SHA-256\n\n`" + info["sha256"] + "`\n"
    file = OUT / f"notes-{tag}.md"
    file.write_text(notes)
    item = release_info(tag)
    if item is None:
        run("gh", "release", "create", tag, "--repo", REPO, "--verify-tag", "--draft",
            "--title", "折跃 " + info["versionName"], "--notes-file", file)
        item = release_info(tag)
    require(item and not item["prerelease"] and item["body"].strip() == notes.strip(),
            "请核对已有发行说明和版本类型")
    if not item["assets"] and item["draft"]:
        run("gh", "release", "upload", tag, apk, "--repo", REPO, timeout=1200)
        item = release_info(tag)
    check_asset(item, apk, info)
    if item["draft"]:
        run("gh", "release", "edit", tag, "--repo", REPO, "--draft=false", "--latest")
    print("匿名回读并逐字节比较 APK…", flush=True)
    retry(lambda: prepare["check_public"](f"{WEB}/releases/download/{tag}/{apk.name}", apk))


def retry(check):
    """仅重试无副作用的公开读取，校验不一致且重试耗尽时阻止后续操作。"""
    for delay in (3, 8, None):
        try:
            return check()
        except (OSError, ValueError, RuntimeError):
            if delay is None:
                raise
            time.sleep(delay)


def verify_online(info):
    """以手机的请求头免登录检查两个入口，区分分发缓存延迟和文件错误。"""
    endpoints = [f"https://raw.githubusercontent.com/{REPO}/main/update.json",
                 f"{API}/contents/update.json?ref=main"]
    for i, url in enumerate(endpoints):
        def check():
            """备用接口会以 Base64 包装仓库原文。"""
            req = urllib.request.Request(url, headers={"User-Agent": "Zheyue-Android", "Cache-Control": "no-cache"})
            with urllib.request.urlopen(req, timeout=20) as response:
                data = json.loads(response.read(65537))
            if i:
                data = json.loads(base64.b64decode(data["content"]))
            require(data == info, "线上清单尚未同步")
        retry(check)
        print("备用清单匹配" if i else "主清单匹配", flush=True)


def publish_manifest(info, commit):
    """只有完成匿名校验后才提交清单和 README；只暂存这两个文件。"""
    verify_input(commit)
    version = info["versionName"]
    readme = ROOT / "README.md"
    link = f"[下载 {version}]({WEB}/releases/download/v{version}/Zheyue-{version}-arm64.apk)"
    content, count = re.subn(r"\[下载 [0-9.]+\]\(https://github\.com/changeBug/zheyue/releases/download/[^)]+\)",
                             link, readme.read_text(), count=1)
    require(count == 1, "README 缺少正式下载链接")
    tmp = OUT / "update.json.tmp"
    tmp.write_text(json.dumps(info, ensure_ascii=False, indent=2) + "\n")
    readme.write_text(content)
    tmp.replace(ROOT / "update.json")
    run("git", "add", "--", "README.md", "update.json")
    run("git", "commit", "-m", f"发布 {version} 手机更新清单与下载入口", "--", "README.md", "update.json")
    run("git", "push", "github", "main")


def sync_private():
    """仅同步原有的 Gitee 私有镜像，不切换工作目录，不把私有历史合入公开分支。"""
    remote = git("remote", "get-url", "--push", "origin")
    require(re.fullmatch(r"(?:https://gitee\.com/|git@gitee\.com:)[A-Za-z0-9_-]+/zheyue\.git", remote)
            and remote == git("remote", "get-url", "origin"), "请核对本机 Gitee 镜像地址")
    old = git("rev-parse", "master")
    head = git("rev-parse", "HEAD")
    base = git("merge-base", old, head)
    require(git("rev-parse", old + "^{tree}") == git("rev-parse", base + "^{tree}"),
            "Gitee 有独立改动，保留原分支，需人工合并")
    if head != base:
        merged = git("commit-tree", "HEAD^{tree}", "-p", old, "-p", head, "-m", "同步折跃正式发行版")
        run("git", "update-ref", "refs/heads/master", merged, old)
    run("git", "push", "origin", "master")


def release_build(version, code, commit, offline):
    """同一提交重跑复用已经核对的 APK，避免重编导致上传与回读的字节不一致。"""
    stamp = OUT / f"release-{version}.json"
    apk = OUT / f"Zheyue-{version}-arm64.apk"
    if stamp.exists() and apk.exists():
        saved = json.loads(stamp.read_text())
        if saved.get("commit") == commit:
            info = verify_apk(apk, version, code)
            require(saved["info"] == info, "上次构建的 APK 已变化")
            return apk, info
    apk, info = build(version, code, offline)
    stamp.write_text(json.dumps({"commit": commit, "info": info}, ensure_ascii=False, indent=2))
    return apk, info


def publish(version, code, previous, offline):
    """源码与版本标签先发布，附件确认为公开可用后才允许客户端检测到新版本。"""
    commit = git("rev-parse", "HEAD")
    verify_input(commit)
    tag = "v" + version
    remote = git("ls-remote", "github", "refs/heads/main", f"refs/tags/{tag}")
    refs = {line.split()[1]: line.split()[0] for line in remote.splitlines()}
    branch = refs["refs/heads/main"]
    published_tag = refs.get(f"refs/tags/{tag}")
    require(git("merge-base", branch, commit) == branch, "远端 main 已变化，请先同步")
    if validate_version(previous, version, code):
        # 限定首次推送的提交范围，避免把其他未经审核的本地分支历史一并公开。
        require(branch == commit or git("rev-parse","HEAD^") == branch and
                len(git("rev-list","--parents","-1","HEAD").split()) == 2,
                "发布提交必须直接基于远端 main，请先审核和同步更早的本地提交")
        require(published_tag in (None, commit), "该标签已经指向其他源码，禁止覆盖")
        require(git("rev-parse", f"{branch}:update.json") == git("rev-parse", "HEAD:update.json"),
                "请勿提前修改手机清单")
        require(git("log", "-1", "--format=%s") == f"release: {tag}", "发布提交标题应为 release: " + tag)
        require(run("gh", "api", f"repos/{REPO}", "--jq", ".permissions.push", capture=True) == "true",
                "当前 GitHub 账号没有发布权限")
        apk, info = release_build(version, code, commit, offline)
        verify_input(commit)
        if git("tag", "--list", tag):
            require(git("rev-parse", tag) == commit, "本地标签已经指向其他源码")
        else:
            run("git", "tag", tag, commit)
        run("git", "push", "--atomic", "github", "main", f"refs/tags/{tag}")
        upload(tag, apk, info)
        publish_manifest(info, commit)
    else:
        # 清单提交已存在但最后推送失败时，只续传该提交，不再创建版本或替换 APK。
        info = previous
        require(published_tag and git("rev-parse", "HEAD^") == published_tag and
                git("log", "-1", "--format=%s") == f"发布 {version} 手机更新清单与下载入口",
                "当前提交不是脚本生成的清单，拒绝重复发布")
        require(set(git("diff", "--name-only", published_tag, commit).splitlines()) <= {"update.json", "README.md"},
                "清单提交混入了其他文件")
        apk = OUT / f"Zheyue-{version}-arm64.apk"
        require(verify_apk(apk, version, code) == info, "本地附件与清单不一致")
        item = release_info(tag)
        require(item and not item["draft"] and not item["prerelease"], "请先核对正式发行版")
        check_asset(item, apk, info)
        if branch != commit:
            retry(lambda: prepare["check_public"](f"{WEB}/releases/download/{tag}/{apk.name}", apk))
            run("git", "push", "github", "main")
    require(git("rev-parse","HEAD:update.json")==git("hash-object","update.json"), "清单未完成提交")
    run(sys.executable, "tools/package-source.py")
    sync_private()
    verify_online(info)
    print(f"发布完成 {WEB}/releases/tag/{tag}")


def main():
    """采用进程锁避免并行创建重复版本。预演不访问发布接口，也不改动线上清单。"""
    parser = argparse.ArgumentParser()
    parser.add_argument("--publish", action="store_true", help="正式发布或恢复上次中断的发布")
    parser.add_argument("--offline", action="store_true", help="Gradle 只使用本地依赖缓存")
    options = parser.parse_args()
    os.chdir(ROOT)
    OUT.mkdir(exist_ok=True)
    os.environ["GIT_TERMINAL_PROMPT"] = "0"
    os.environ["GH_PROMPT_DISABLED"] = "1"
    os.environ["GH_PAGER"] = "cat"
    # Git 调用钩子时设置的临时索引不能传给后续清单提交。
    os.environ.pop("GIT_INDEX_FILE", None)
    with (OUT / ".release.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        version, code = versions()
        old = json.loads((ROOT / "update.json").read_text())
        prepare["notes"](version)
        if options.publish:
            publish(version, code, old, options.offline)
        else:
            require(validate_version(old, version, code), "该版本已经发布")
            _, info = build(version, code, options.offline)
            print(json.dumps(info, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
