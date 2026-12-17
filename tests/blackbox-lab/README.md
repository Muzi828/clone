# 分身空间兼容组件

主程序通过同签名的 `com.clonebox.compat` 启动所有分身。这里还保留独立的对照包和宿主测试代码。正式组件没有桌面图标、调试入口或探针 APK。

## 配套构建

本机使用 JDK 17、Android SDK 35 和 37、Build Tools 35.0.0、Gradle 8.9 和 9.5.0，均放在根目录的 `.toolchain`。另需 Git、Python 3.9 以上及本项目的本地签名配置。首次准备上游仓库后，在项目根目录运行以下命令。

```powershell
git clone https://github.com/fdavids77/BlackBoxReborn.git build/engine-bbr
& ./scripts/build-compat.ps1 -OutputDir build/0.1.10
```

已有工作副本只需确认包含 [7d0a947e](https://github.com/fdavids77/BlackBoxReborn/tree/7d0a947e26de762cc096037ad6fab4565bc57a0d)。[prepare.py](prepare.py) 从固定提交提取 Android Java 部分、反射模块和许可文件，使用本地工程编译。脚本检查签名、权限和原生库对齐。安装 `CloneBox-compat.apk` 和 `CloneBox-preview.apk` 时保留各自旧包和数据。应用内更新目前仅覆盖主程序。

## 启动与数据

- [CompatEngine](../../app/src/main/java/com/clonebox/app/CompatEngine.java) 核对组件签名和权限。显式启动请求只携带一次性 Binder，卡片 UUID、包名和坐标由已核对的组件通过进程间调用读取。
- 组件按卡片分配虚拟用户。首次启动导入手机原应用，使用完整 APK 解析结果并选择启用的启动页。保留系统存储卷信息。原版应用需继续安装。旧登录态、旧专属相册不会复制。
- [GuestLocation](src/GuestLocation.java) 按虚拟用户和包名原子保存定位配置。旧版 16 字节坐标仍表示指定地址，只有明确的 `systemLocation=true` 且无坐标时才保存跟随系统标记。缺失或损坏的配置不会触发手机定位。切换配置时先停止该分身。
- 指定地址通过受支持的 Android 定位接口提供模拟位置。跟随系统时，按本卡开关、组件授权和应用清单检查读取与交付权限。页面不可见时暂停系统定位监听，除非来宾声明后台定位、组件已获系统「始终允许」且此卡单独允许后台定位。按 [Android 授权流程](https://developer.android.com/develop/sensors-and-location/location/permissions/background)先申请前台定位，后台由用户选择。后台常驻、第三方 SDK 和业务表现需分别测试。组件能读取网络及 Wi-Fi 状态，不能修改 Wi-Fi。
- [GuestAccess](src/GuestAccess.java) 按卡保存位置、通知和应用列表开关。系统 UID 和系统授权由组件共用。为及时反映权限变化，分身进程使用 [Android 本地权限缓存控制](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/main/core/java/android/permission/PermissionManager.java)，保留系统权限检查。测试步骤见[权限验收探针](../access-probe/README.md)。
- 当本卡未获系统位置访问资格或已指定地址时，[GuestWifi](src/GuestWifi.java) 限制读取扫描结果和接入点标识，电话服务适配层限制基站查询。不会虚构附近网络或基站。依赖网络定位的应用可能无法定位。
- 定位监听使用分身进程的独立队列，Android 再按调用方指定的 Executor 或 Looper 派发。固定位置订阅绑定注册时的配置，交付前复核配置和授权。手机的卫星测量数据及硬件控制命令不经此接口转发。
- 诊断标签 `CloneBoxRoute` 仅按进程输出去重的事件类型。配置和 `check-ready` 只代表引擎已就绪。`cache-fixed` 表示返回指定位置缓存，`single-fixed` 和 `listener-fixed` 表示已交给 Android 回调入口。入口返回与应用页面采用位置是两件事。
- 仅在本地对照构建中，可显式传递 Gradle 参数 `-ProuteDiagnostics=true`。前 100 次受支持的入口查询按已知 SDK 命名空间分类，仅把去重后的来源与事件编号交给引擎进程，在 `CloneBoxEngine` 中记录。不记录调用栈、地址、坐标、网络标识和包名。`callback-fixed` 表示提交返回，`read-fixed` 和 `read-again` 表示首次和后续批次中的位置元素被读取，无法说明业务页采用了该位置。默认关闭该采样，配套构建脚本也显式关闭。缺少日志不能证明应用没有发起请求。
- 系统 WebView 的独立渲染服务保留原始连接和实例名。每个分身仍按虚拟用户、包名和进程名区分 WebView 数据。保持证书校验和默认缓存策略。

## 复测

启动对照包使用调试变体，先通过上面的脚本准备源码，然后运行 `.toolchain/gradle-9.5.0/bin/gradle.bat -p tests/blackbox-lab assembleDebug`。该包 ID 为 `com.clonebox.bbrlab`，与正式组件分开。测试入口 `top.niunaijun.blackbox.LabActivity` 的 `test` 参数支持 `probe`、`B` 和 `target`。前两个使用固定测试点，最后一个加载手机已安装的跨越运力。

另有可选的 `web` 对照。先按上述步骤准备源码与定位探针。在项目根目录设置好 JDK、SDK 和 Gradle 缓存环境后，运行以下命令生成带网页探针的调试包。

```powershell
& .toolchain/gradle-8.9/bin/gradle.bat -I tests/webview-probe/init.gradle :probe:assembleDebug
Copy-Item -LiteralPath probe/build/webview-probe/outputs/apk/debug/probe-debug.apk -Destination build/webview-probe.apk
python tests/blackbox-lab/prepare.py
& .toolchain/gradle-9.5.0/bin/gradle.bat -p tests/blackbox-lab assembleDebug
python tests/engine-lab/check_apk.py --blackbox
```

通过审计后将调试包装到测试设备，启动 `adb shell am start -n com.clonebox.bbrlab/top.niunaijun.blackbox.LabActivity --es test web`。探针在弹窗中先渲染内嵌色块，再用新 WebView 自动加载 `https://example.org/`。不涉及账号或短信。已安装的探针会复用，更新探针代码后请使用新的测试环境。

检查 `CloneBoxWebProbe` 日志，两阶段都应有 `postVisualStateCallback`，联网阶段应为 `blocked=false`，且无主框架错误。初次冷启动时，网页探针和无联网声明的定位探针都应记录 `internet-matches-manifest=true`。前者允许联网，后者自查返回拒绝。该检查只描述应用层权限查询，同一组件内的分身共用 Android 系统 UID。

HTTPS 页面绘制成功后，探针关闭弹窗，自动从 `singleTask` 根页进入中间页、末页，再由末页请求返回根页并结束自身。检查 `CloneBoxTaskProbe` 的 `result=PASS`，原实例仅收到一次新 Intent 并恢复一次，中间页已销毁且未重复恢复。该流程只用探针自己的三个 Activity。修复在 [TaskNavigation.java](src/TaskNavigation.java) 和 [prepare.py](prepare.py) 中按分身及目标任务处理，界面回调在分身主线程执行。

宿主测试使用 `-I tests/blackbox-lab/host-test/init.gradle :app:assembleReleaseAndroidTest` 单独构建同签名测试 APK。`inspect` 只报告计数和密钥是否可读取。`launch` 需要将宿主首页切至前台，调用真实卡片的启动方法，检查请求和坐标是否保持不变。启动验收还要观察目标页面，详见[设备记录](../../docs/DEVICE-TEST.md)。完成后移除测试 APK。
