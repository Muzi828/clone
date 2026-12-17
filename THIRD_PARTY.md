# 第三方来源、许可与修改记录

本清单核对日期为 2026-12-16，范围包括当前 APK 的两个 Maven 运行依赖与关键 native 组件。许可文本保存在 [third_party/licenses](third_party/licenses/)，下载来源和 SHA-256 在 [license-sources.json](third_party/license-sources.json)。这是实际来源记录，不是对全部上游代码权属或所有发行场景的法律保证。

## 独立兼容组件

从 0.1.10 开始，本地配套构建使用 [BlackBoxReborn 固定提交 7d0a947e](https://github.com/fdavids77/BlackBoxReborn/tree/7d0a947e26de762cc096037ad6fab4565bc57a0d) 的部分 Java 源码、AIDL、资源、反射模块和注解处理器。筛选与兼容修改见 [prepare.py](tests/blackbox-lab/prepare.py)，附加依赖见 [build.gradle](tests/blackbox-lab/build.gradle)。该提交的 [LICENSE](https://github.com/fdavids77/BlackBoxReborn/blob/7d0a947e26de762cc096037ad6fab4565bc57a0d/LICENSE) 文本为 Apache-2.0，已原样打入组件 assets。该提交的 README 同时声明 GPL-3.0。两处声明存在差异，对外分发前需核实授权及对应源码要求。

主程序启动过渡页参考 [NestSpace 的 LaunchLoadingView](https://github.com/chuccp/NestSpace/blob/1738a675f0c834c1b2db9a5eba07b522b698dbdf/app/src/main/java/com/coke/nestspace/container/LaunchLoadingView.kt) 的布局，使用 Android Canvas 独立绘制。NestSpace 对照引擎未打入配套 APK。

## 主程序构建

根目录 `settings.gradle` 为引擎选择 `vendor/VirtualApp/lib/clonebox.gradle`。仅运行根目录构建；`vendor/VirtualApp/lib/build.gradle` 保留为历史上游文件，不参与本 APK 构建。

| 组件 | 使用版本／来源 | 核实结果与依据 | 本地许可文本 |
| --- | --- | --- | --- |
| VirtualApp 引擎 | [ISEKHON/VirtualApp，b3c634ad7941765df3da84a207aca94b7861afae](https://github.com/ISEKHON/VirtualApp/tree/b3c634ad7941765df3da84a207aca94b7861afae) | 根目录 Apache-2.0；各文件原版权声明保留。嵌套第三方组件按自己的许可处理。 | [Apache-2.0](third_party/licenses/VirtualApp-Apache-2.0.txt) |
| `me.weishu:free_reflection:3.0.1` | [FreeReflection 提交 f1a175e231bd50866e8521772b264ec58f287336](https://github.com/tiann/FreeReflection/tree/f1a175e231bd50866e8521772b264ec58f287336) | MIT，Copyright 2018 weishu；该提交 `library/build.gradle` 明确发布版本 3.0.1。缓存 POM 没有许可证字段，因此以对应源码 LICENSE 为依据。 | [MIT](third_party/licenses/FreeReflection-3.0.1-MIT.txt) |
| `org.lsposed.hiddenapibypass:hiddenapibypass:6.1` | [v6.1 / 71aaad4ce558530b4788da67d0e3d9bb3596e9d3](https://github.com/LSPosed/AndroidHiddenApiBypass/tree/71aaad4ce558530b4788da67d0e3d9bb3596e9d3) | Apache-2.0；该版本 Maven POM 与源码 LICENSE 一致。 | [Apache-2.0](third_party/licenses/HiddenApiBypass-6.1-Apache-2.0.txt) |
| Cydia Substrate | [vendored Substrate 源码](vendor/VirtualApp/lib/src/main/jni/Substrate/)；具体独立上游版本未标注 | 文件头明确 LGPL-3.0-or-later，Copyright 2008–2011 Jay Freeman (saurik)。`Android.mk` 将 Substrate 源文件编译进 `libva++.so`，不能只因位于 Apache 根目录而改称 Apache。 | [LGPL-3.0](third_party/licenses/LGPL-3.0.txt) 和其引用的 [GPL-3.0](third_party/licenses/GPL-3.0.txt) |
| And64InlineHook | [vendored source](vendor/VirtualApp/lib/src/main/jni/A64Inlinehook/And64InlineHook.cpp)，原作者 [Rprop](https://github.com/Rprop/And64InlineHook) | 源文件包含完整 MIT 文本，Copyright 2018 Rprop。许可副本从实际 vendored 文件头提取。 | [MIT](third_party/licenses/And64InlineHook-MIT.txt) |
| Facebook libfb/fbjni 旧代码 | [vendored fb](vendor/VirtualApp/lib/src/main/jni/fb/)；对照 [React Native v0.50.0](https://github.com/facebook/react-native/tree/v0.50.0/ReactAndroid/src/main/jni/first-party/fb) | 文件头引用 BSD 许可及 PATENTS；`assert.cpp` 与该 tag 对应文件逐字一致。保留该历史版本的 BSD 三条款文本和附加专利授权，未把所有 fb 文件逐一证明为相同修订。 | [BSD](third_party/licenses/Facebook-libfb-BSD.txt)、[PATENTS](third_party/licenses/Facebook-libfb-PATENTS.txt) |
| Hacker Disassembler Engine 64 | `Substrate/hde64.c`, `hde64.h`, `table64.h` | 实际文件保留 Vyacheslav Patkov 2008–2009 版权，但未附完整许可或修订号；补充 [MinHook LICENSE 中明确对应 HDE64 的 BSD 两条款文本](https://github.com/TsudaKageyu/minhook/blob/master/LICENSE.txt)。这是来源补充，不代表已证明二者逐字相同。 | [HDE64 BSD](third_party/licenses/HDE64-BSD-2-Clause.txt) |

两个在用 Maven POM 原文位于 [metadata](third_party/metadata/)。Android SDK/NDK、Gradle 和 JDK 是本地构建工具，不作为本仓库源码或 APK 附件重新分发。NDK 构建可能链接工具链运行库；此清单不是逐目标文件的完整 SBOM。

## 已移出 APK 的依赖

以下依赖曾被上游引擎声明，本项目已删除活动 Gradle 引用和 Xposed 初始化／模块加载代码；`VirtualCore.isXposedEnabled()` 固定返回 `false`。禁用标记文件不再是唯一保障，最终发行应检查运行时依赖树确认没有重新引入。

| 移除组件 | 核实记录 |
| --- | --- |
| `exposed-core:0.8.1` | [android-hacker/exposed](https://github.com/android-hacker/exposed/tree/a593ccd970c9276bb51fb9a42889b930577e1217) 递归树未发现 LICENSE/COPYING/NOTICE，缓存 POM 未声明许可，所检查 ExposedBridge.java 也未带许可头。未据此认定可按 Apache 重新分发。 |
| `exposed-xposedapi:0.4.6` | POM 未声明许可；exposed 的 `.gitmodules` 指向 [android-hacker/XposedBridge 的 patch 分支](https://github.com/android-hacker/XposedBridge/tree/patch)，没有完成 0.4.6 二进制与该源码的精确对应核验。 |
| `epic:0.11.1` | [精确 tag 0.11.1 的 LICENSE](https://github.com/tiann/epic/blob/b1b811942d13858c0408569b890c91b6b01e140c/LICENSE) 为 Apache-2.0，包含 AOSP、rovo89/Tungstwenty、Alibaba、weishu 版权声明；因功能不用而一并移除。 |
| ReLinker 1.2.3 | exposed-core 的传递依赖，随着 exposed-core 移除；不再列为当前 APK 使用组件。 |

上述旧 POM 仅作为审计元数据保留，不包含其 AAR 二进制或源代码副本。历史上游 build.gradle 中的坐标不表示当前 APK 仍打包这些库。

## 本地修改与再分发材料

本地修改包括独立宿主、AGP8 构建、精简权限、私有图片列表与内容访问代理、独立存储路径、失败关闭、现代定位回调与明确模拟标记、有效定位时间戳、split APK 处理以及移除 Xposed 模块加载。完整修改以本仓库版本历史为准；源码保留原作者声明。

发布源码及二进制时，应一起保留本清单、许可文本和适用的版权／NOTICE／PATENTS。Apache 类组件的修改文件应保留明确修改说明；MIT/BSD 组件的许可与版权文本应随副本保留。Substrate 的 LGPL 文本涉及对应源码、修改以及组合程序重新链接的条件：本仓库提供实际使用的 native 源码、宿主源码和构建脚本，发行包应指向同一版本源码，不能把第三方代码改称项目独占许可。是否还需提供额外重新链接或安装材料，要按具体发行方式核对，不能仅以“源码公开”替代核对。

本清单记录的 libfb 历史版本对应范围、HDE64 修订对应、所有传递 native 代码及最终发行组合的完整许可审查仍有范围限制。应用运行功能验证与许可证来源核对是两项不同工作。
