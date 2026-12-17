# NestSpace 分身引擎对照测试

本目录用于验证小米 15（Android 17）上的启动兼容性，不参与正式版构建。源码固定在 [NestSpace 1738a67](https://github.com/chuccp/NestSpace/tree/1738a675f0c834c1b2db9a5eba07b522b698dbdf)。保留 Apache 2.0 许可和变更标注，仅编译 Java、Kotlin 容器和必要接口。未打包上游桌面、远程控制、原生扩展或跨越运力 APK。宿主包名为 `com.clonebox.nestlab`，无桌面图标，显式入口要求 `android.permission.DUMP`。

## 实测结果

- 目标为跨越运力 5.6.3（328）。只读使用已安装 APK 前，比对导入副本与原包的 SHA-256。各实例使用自己的存储目录和 Android 应用上下文。对照宿主的 targetSdk 37、33、30 均进入 `Application.onCreate` 后收到 SIGABRT，未显示首屏。进程在四个目录读写成功和应用绑定后留下 `application-create`，未留下 `application-created`。日志未说明中止的具体原因。
- 自有探针 A、B 在两个进程分别读到上海、北京测试点。正序、反序核对 GPS、网络、融合定位的缓存、当前定位、监听共 9 项，每个分身均通过且保留模拟标记。只在单个测试空间内按包名和实例 ID 区分，进程共用宿主 UID。没有声明定位权限或修改系统定位。测试未使用正式版保存的位置，也未验证跨越运力自身取位。
- 分身大师的系统日志出现 DroidPlugin 相关组件，同机能到登录页。[360 的 SDK 介绍](https://bbs.360.cn/thread-16141292-1-1.html)说明引擎源自分身大师。公开介绍未说明对本机系统版本、目标应用或逐实例定位的支持。开源 [DroidPlugin](https://github.com/DroidPluginTeam/DroidPlugin) 与商业 SDK 的能力需分别验证。

## 构建和复测

在项目根目录的 PowerShell 中使用本地 JDK 17 和 Android SDK。首次准备上游代码时执行下列命令，已有相同提交的干净检出可直接复用。

```powershell
git clone https://github.com/chuccp/NestSpace.git build/engine-nest
git -C build/engine-nest checkout --detach 1738a675f0c834c1b2db9a5eba07b522b698dbdf
```

```powershell
$env:JAVA_HOME = (Resolve-Path .toolchain/jdk).Path
$env:ANDROID_HOME = (Resolve-Path .toolchain/android-sdk).Path
$env:GRADLE_USER_HOME = (Resolve-Path .toolchain/gradle-home).Path
& .toolchain/gradle-8.9/bin/gradle.bat -I tests/device-lab/lab.gradle :app:stageLocationProbe
python tests/engine-lab/prepare.py
& .toolchain/gradle-9.5.0/bin/gradle.bat -p tests/engine-lab assembleDebug
python tests/engine-lab/check_apk.py
```

在清理构建目录后需重新执行 `prepare.py`。对照构建时给 Gradle 增加 `-PlabTargetSdk=33` 或 `-PlabTargetSdk=30`。在单台已连接测试设备上，安装经过检查的调试包，按需指定 `A`、`B`、`target`。

```powershell
$adb = (Resolve-Path .toolchain/android-sdk/platform-tools/adb.exe).Path
& $adb install -r --user 0 tests/engine-lab/build/outputs/apk/debug/CloneBoxNestLab-debug.apk
& $adb shell am start -W -n com.clonebox.nestlab/com.coke.nestspace.CloneLabActivity --es test A
& $adb shell run-as com.clonebox.nestlab cat no_backup/lab-stages
```

`dispatched` 表示已分发。启动验收还需确认目标 Activity 实际进入前台、可交互且持续存活。跨越运力仅观察首屏，不代替用户同意协议或登录。另见 [BlackBoxReborn 对照](../blackbox-lab/README.md)。
