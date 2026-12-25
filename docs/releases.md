# 折跃版本维护

应用只读取GitHub changeBug/zheyue 的 main 分支的 update.json。发行版、内核和订阅各自更新，不需要将访问令牌写入客户端。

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
