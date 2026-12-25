# 内核运行与维护

## 版本固定

| 组件 | 本次构建 | 位置 |
| --- | --- | --- |
| Mihomo | v1.19.36 | [上游发布页](https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.36) |
| 原始源码 | 上游标签 ZIP，提交 `d3dadabf36a8bc9b957f3b023e2b41d47cc17cd0` | [源码归档](mihomo-v1.19.36-source.zip) |
| Android 集成 | arm64-v8a、gVisor、文件描述符接入 | [构建脚本](../tools/build-core.sh) |
| 内核许可证 | 上游原文 | [LICENSE-Mihomo](LICENSE-Mihomo) |
| Country.mmdb | 2026-12-22 | [地区数据源](https://github.com/MetaCubeX/meta-rules-dat/releases) |
| 校验值 | SHA-256 | [versions.properties](versions.properties) |

原始配置不会直接作为内核的完整配置执行。应用独立生成内核工作目录，通过匿名管道传入白名单处理后的节点及本机运行参数。核心与应用的管理通信走应用私有目录下的 Unix Socket。原生程序随 APK 一并签名，系统安装时释放到 nativeLibraryDir，避免从可写数据目录加载独立下载的程序。

## 应用内更新的边界

折跃以 Android 16 为目标，通过 `execve` 从安装目录启动原生内核。[Android 10 起的执行限制](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission)禁止这类应用用同样方式启动下载到应用可写目录的程序。上游通用二进制也缺少下面两处适配。

从 0.1.9 开始，应用分别查询 GitHub 上的折跃版本与 Mihomo 稳定版。只有折跃 APK 提供安装入口，安装前核对摘要、包名、签名和递增的版本号。

## Android 变动

构建脚本通过 Go overlay 对源码中的两个文件作局部替换，上游 ZIP 保持原样。

1. `listener/sing_tun/server_android.go` 使用同版本上游的 VPN 宿主适配分支。Android 应用过滤由 VpnService.Builder 完成，不需要 root 或读取系统包数据库。
2. `constant/metadata.go` 保留原目标地址字段供应用查询连接所属 UID。在 Fake-IP 模式下，即使内核已将目标恢复为域名，应用仍可用系统网络 API 识别连接归属。连接清单只保留在内存中。

启动器位于 `app/src/main/cpp/launcher.c`，负责复制 stdin、stdout 和 VPN 文件描述符、启动内核及回收子进程。服务退出会回收隧道，进程异常终止时由系统父进程死亡信号终止关联的子进程。

## 复现

Git 仓库不存储大型原生二进制文件，请先编译内核。本地源码交付包已附二进制，只有重新编译内核时需要 Go。此次使用 Go 1.26.12、Android NDK 27.1.12297006、Python 3、unzip、shasum 和 JDK 17。源码归档随附，Go 模块缓存为空时需要联网拉取 go.mod 和 go.sum 锁定的依赖。

```sh
./tools/build-core.sh
# 仅在有意更换内核或工具链并核验构建来源后，按输出更新 core/versions.properties 的 bundledCoreSha256。
./gradlew assemblePersonal assembleDebug assembleDebugAndroidTest
python3 tools/check-apk.py
```

复现不同工具链可能生成不同摘要。检查来源、对比代码变更、验证 16 KB ELF 加载段和实际 VPN 收发后，再记录更新后的 `bundledCoreSha256`。不要将通用 CLI 发布文件直接覆盖到手机。

## 升级清单

1. 核对官方稳定版本与变更说明，获取对应标签源代码并核对摘要。更新 `core/versions.properties` 及归档文件。只调整地区库时同时更新 `geoDate`、`geoSha256` 和随包数据文件。
2. 确认 TUN、控制接口、路由模式、选中节点和原始目标地址字段仍与当前实现兼容。若上游已提供等价能力，优先移除不再需要的 overlay。
3. 重新构建，运行单元测试、设备测试和 APK 检查，再在空白配置及已导入配置的设备分别试装。核对快速取消、通知断开、切换节点、桌面组件以及真实 HTTPS 路由。
4. 更新应用版本并沿用原签名，使用覆盖安装保留本机资料。公开分发前应另外整理第三方依赖许可、源码交付和正式签名安排。
