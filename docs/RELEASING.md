# 构建、发布和覆盖更新

下载入口：[Muzi828/clone Releases](https://github.com/Muzi828/clone/releases)。安装 `CloneBox-preview.apk`；`CloneBox-probe.apk` 是独立验收工具。项目当前以兼容性测试版发布，构建成功不等于跨越运力或全部小米机型已通过真机测试。

## 用户更新

1. 旧版没有更新入口时，从 Releases 安装一次 0.1.0-preview.3 或更新的主应用。以后直接在「我的 → 检查更新」下载。
2. 检查通过后点「安装更新」。首次可能需在安卓设置中允许本应用安装软件，返回并按系统提示确认。正式发布的后续 APK 保持同一应用包名和签名，并增加 `versionCode`，才能保留应用数据进行更新。
3. 更新后核对分身、坐标及导入图片，按 [真机验收说明](DEVICE-TEST.md) 复测目标应用。

早期 `app-debug.apk` 或通过 `scripts/build.ps1` 生成的文件使用调试签名，不能直接覆盖正式签名的 APK。Release 附件 `CloneBox-preview.apk` 使用固定的发布签名；preview 名称表示兼容性测试状态。若已装调试版，应先评估其中数据是否需要保留；卸载会移除分身及导入图片。本项目没有实现跨签名数据迁移，也没有后台自动更新器。

## 版本发现和安装

更新页仅在用户主动点击时联网。查询最近 20 个公开发布版本，包含预览版。GitHub API 限流时尝试同仓库的 Atom 发布订阅。标签采用 v主版本.次版本.修订号 或在其后追加 -preview.正整数。保持版本名及 Android versionCode 单调递增。每个版本须同时发布主 APK、build-info.json 和 SHA256SUMS.txt。更新不依赖仓库的 About 内容。

先检查发布文件来源、版本和校验值。下载并核对 Android 应用包名、版本号及系统读取的实际签名，写入 PackageInstaller 时重新验证摘要，由系统要求安装确认。安装器回调仅发往应用内部，前台更新页负责打开确认提示。没有后台检查、静默升级或自动降级。测试构建使用不同的调试签名，不能用于测试发布包覆盖升级。

可在发布后运行 Android real in-app update smoke。它用带更新入口的临时低版本同签名安装包在 API 34 模拟器中测试完整升级，核对版本号、UID、首次安装时间和重新启动。测试基线仅用在临时运行器上，不作为附件发布。它不代表旧版已经具备更新功能。

## 首次配置签名

发布工作流使用长期保留的同一把密钥。密钥文件只保留在本地受保护目录及 GitHub Actions Secret 中，不提交到仓库，不上传为 artifact 或 Release 附件。请另行妥善备份密钥、别名和密码；丢失旧密钥会影响现有安装的覆盖更新。

在仓库 **Settings → Secrets and variables → Actions** 配置以下 Repository secrets：

| 名称 | 内容 |
| --- | --- |
| `CLONEBOX_KEYSTORE_BASE64` | `clonebox-release.jks` 文件的完整 Base64 编码 |
| `CLONEBOX_STORE_PASSWORD` | 密钥库密码 |
| `CLONEBOX_KEY_PASSWORD` | 签名密钥密码 |
| `CLONEBOX_KEY_ALIAS` | 签名密钥别名 |

配置方式见 [GitHub Secrets 官方说明](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets)。不要在 Issue、聊天、构建命令参数或日志中粘贴密码。工作流从 Secret 还原临时密钥文件，通过环境变量传给 Gradle，构建结束删除临时文件。

Gradle 签名接口为 `CLONEBOX_KEYSTORE_FILE`、`CLONEBOX_STORE_PASSWORD`、`CLONEBOX_KEY_PASSWORD` 和 `CLONEBOX_KEY_ALIAS`。主应用和验收工具都使用该密钥；CI 会验证两个 APK 的签名与配置密钥一致，避免误发 unsigned/debug 包。

## 手动构建测试包

进入仓库 **Actions → Android signed APK → Run workflow**，选择已提交的分支。手动执行只构建，不创建 Release。成功后下载 `clonebox-signed-<commit>` artifact，解压得到：

- `CloneBox-preview.apk`：主应用的正式签名测试包。
- `CloneBox-probe.apk`：正式签名验收工具。
- `SHA256SUMS.txt`：两个 APK 的 SHA-256 文件校验值。
- `signing-cert-sha256.txt`：公开的签名证书指纹，不包含私钥。
- `build-info.json`：源码提交、版本与工具链信息。

工作流安装 Java 17、Gradle Wrapper 8.9、Android SDK 30/35、Build Tools 35.0.0、NDK 21.4.7075529，并编译已纳入仓库的完整引擎源码；无需 Git submodule。Gradle 分发校验和固定在 Wrapper 配置内，GitHub Actions 固定到已核验的提交 SHA。依赖版本与构建参数固定以便重复构建，但不承诺不同时间构建的 APK 字节完全相同。

## 发布新版本

1. 修改 `app/build.gradle` 中的 `versionName` 与 `versionCode`。`versionCode` 必须高于已经发布的版本；如果验收工具有变化，也递增 `probe/build.gradle` 的版本。不要通过修改已发布标签重发同一版本。
2. 提交完整修改，先手动运行构建。安装其签名 artifact，完成针对本次修改的真机验证并更新 `docs/DEVICE-TEST.md` 中的实际结果。
3. 给确认的提交创建与主应用 `versionName` 严格匹配的标签。例如 `versionName '0.1.1-preview'` 对应 `v0.1.1-preview`：

```bash
git tag v0.1.1-preview
git push origin v0.1.1-preview
```

4. 推送 `v*` 标签后，工作流运行坐标边界测试、release 构建、合并 Manifest 隐私声明检查和 APK 签名验证。标签与 APK 版本不符会停止发布。
5. 全部检查通过后，工作流创建 Release 草稿，上传 APK、校验值及构建信息，最后发布为 **Prerelease**。上传中断可以重跑并继续未发布的草稿；已发布版本不会被工作流替换，应使用新版本和新标签。
6. 在 [Releases](https://github.com/Muzi828/clone/releases) 确认附件可下载，并用已安装上一正式签名版本的手机验证覆盖更新及数据保留。

自动检查针对打包内容和签名；设备隔离、跨越运力登录/定位、HyperOS 后台行为仍以记录的真机测试为准。当前工作流统一发布 Prerelease；准备稳定版时应先完成对应验收，再明确调整发布策略。

## 文件校验

Linux 可在下载目录运行：

```bash
sha256sum --check SHA256SUMS.txt
```

macOS 对应命令为 `shasum -a 256 -c SHA256SUMS.txt`。

Windows PowerShell 可用以下命令取得本地哈希，与下载的 `SHA256SUMS.txt` 对照：

```powershell
Get-FileHash -Algorithm SHA256 .\CloneBox-preview.apk, .\CloneBox-probe.apk
```

文件哈希确认下载内容完整。覆盖更新能否成立还依赖 Android 校验的签名、包名和版本号；工作流提供的签名证书指纹用于核对签名是否保持一致。
