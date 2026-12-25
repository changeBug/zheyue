# 折跃版本维护

## 本机自动发布

在原签名电脑安装 GitHub CLI 并授权，确认 GitHub 的公开仓库为远端 github，Gitee 私有镜像为 origin。自动发布只在本地启用，源码包不含凭据。首次安装前应检查该仓库未配置其他 hooksPath，也不要覆盖已有钩子。可以用 \`cp -n tools/post-commit .git/hooks/post-commit\` 安装。

1. 在 app/build.gradle 递增 versionName 和 versionCode，在 CHANGELOG.md 写对应版本的 1 到 8 条功能。保留原 update.json。检查所有待公开的代码和文档，排除个人资料。可以运行 \`python3 tools/release.py --offline\` 在本机预演构建。
2. 在 main 暂存审核过的文件，用 \`git commit -m "release: v0.1.12"\` 提交，下一版替换为实际版本。只有这种标题才会启动发布。普通提交、保存文件、标签切换和脚本生成的清单提交均不触发。设置 ZHEYUE_OFFLINE_BUILD=1 可以让 Gradle 使用离线依赖，ZHEYUE_SKIP_RELEASE=1 可跳过本次发布。
3. 本机执行单元测试、Lint、构建、核验签名和内核，推送源码及标签并创建 GitHub 草稿。确认附件大小和 SHA-256 后才公开，再免登录逐字节比对 APK，通过后才推送手机清单和 README，生成本地源码包并同步 Gitee。最后检查手机的主、备用清单。脚本不会连接设备或安装应用。
4. Git 提交成功只表示代码已保存，请以脚本末尾“发布完成”和线上清单为准。中途失败可在相同提交执行 \`python3 tools/release.py --publish\`，使用原有 APK 恢复，不覆盖同名附件。清单同步之后的镜像或网络检查错误不会撤回已发布的更新。

## 手动发布

应用只读取 GitHub changeBug/zheyue 的 main 分支的 update.json。发行版、内核和订阅各自更新，不需要将访问令牌写入客户端。

1. 递增 app/build.gradle 中的 versionCode 和 versionName，修改 README 下载链接，在 CHANGELOG.md 顶部按现有格式写入该版本的 1 至 8 条说明。
2. 按 README 构建与测试。沿用已发布 APK 的签名，核对上一版与新版的 apksigner verify --print-certs 证书 SHA-256。将个人版复制到 output/Zheyue-版本号-arm64.apk。
3. 提交源码，创建同版本标签（例如 v0.1.10）。在 GitHub 发行版中选择该标签，上传同名 APK。不要将大型 APK 直接作为普通 Git 文件提供给客户端，匿名访问可能要求登录。
4. 在工程根目录运行以下命令，将示例文件名替换为待发布版本。附加 --preview 时只预览清单。正式生成会校验 APK 和上游源码摘要，并匿名回读线上附件。

   ```sh
   python3 tools/prepare-update.py output/Zheyue-0.1.10-arm64.apk
   ```
5. 审核生成的 update.json，最后单独提交并推送到 GitHub main 并同步到 Gitee 私有仓库。只有此步完成后才触发客户端更新。验证同版本无提醒、旧版本展示逐条说明、下载进度、取消与重试、安装前校验。
6. 若附件有误，先撤下错误清单或恢复上一份已验证清单，再使用更高的版本号重发。客户端不会自动降级。

源码包含固定的内核归档、构建脚本和许可证。不得上传签名密钥、个人订阅、本机配置或测试日志。

## 从本机上传 GitHub Releases

安装 [GitHub CLI](https://cli.github.com/)，首次使用时运行 `gh auth login --hostname github.com --web` 完成授权，再运行 `gh auth status --hostname github.com` 检查登录状态。发布账号需要能写入该仓库。以下操作都显式指定 GitHub 仓库，避免选中 Gitee 远端。

先完成上述构建与签名核对，推送已审核的源码和对应 Git 标签。以下以 0.1.11 为例，执行前核对版本和附件路径。

```sh
version=0.1.11
repo=changeBug/zheyue
apk="output/Zheyue-$version-arm64.apk"
python3 tools/prepare-update.py "$apk" --preview > "output/preview-$version.json" &&
python3 -c 'import json,sys; print("\n".join("- " + item for item in json.load(sys.stdin)["notes"]))' < "output/preview-$version.json" > "output/notes-$version.md" &&
gh release create "v$version" "$apk" --repo "$repo" --verify-tag --draft --title "折跃 $version" --notes-file "output/notes-$version.md"
```

上传中断时，先用 `gh release view "v$version" --repo "$repo" --json isDraft,assets` 查看草稿与附件。仅当草稿已创建且缺少 APK 时，运行下面的命令单独补传。

```sh
gh release upload "v$version" "$apk" --repo "$repo"
```

确认草稿指向正确标签，附件名称、大小及摘要无误后，执行 `gh release edit "v$version" --repo "$repo" --draft=false` 公开发行版。随后按第 4、5 步匿名回读并更新清单。不要覆盖已发布的同名 APK。

参见 [创建发行版](https://cli.github.com/manual/gh_release_create)、[上传附件](https://cli.github.com/manual/gh_release_upload)和 [GitHub 附件 API](https://docs.github.com/en/rest/releases/assets#upload-a-release-asset)。
