# 指定图片模式：实现与验收

此功能是 VirtualApp 容器的兼容性保护，不是 Android 操作系统级的恶意代码隔离。宿主和所有分身使用同一个真实 UID。不能宣称它能阻止有意绕过 Java/native hooks 的恶意分身读取宿主私有目录或其他分身目录。不要在完成实机验收前把本测试版当作敏感照片保险箱。

## 数据路径

- 宿主只能通过用户主动选择导入图片，复制到 `filesDir/spaces/<虚拟 userId>/Pictures`。不保留真实相册 URI，不申请真实相册或所有文件权限。
- 每个分身使用独立虚拟 userId。显示名称改变不会改变 userId 或目录。
- `VASettings.ENABLE_SELECTED_PHOTOS = true` 必须在每个进程的 `VirtualCore.startup` 之前设置。
- `SelectedPhotoAccess` 只枚举当前 userId 的 Pictures 直属普通图片文件。目录、未知扩展名、指向目录之外的符号链接不会返回。文件 ID 由 userId 和文件名的 SHA-256 截断值生成。
- 返回的是虚拟 `content://media/external/images/media/<id>` URI。没有对外公开文件的 provider，也不授予 Android 真实 MediaStore URI 权限；URI 在调用分身自己的 MediaStore hook 中解析。它不能选择其他 userId。它不是密码或安全令牌。
- 宿主导入后应及时释放临时 URI 访问权。即便不持久化，系统 photo picker 的临时授权仍可能存续到宿主 Activity 结束；共享 UID 的敌意代码隔离不在本实现能力范围内。

## 已实现的限制

1. 库 Manifest 移除了真实位置、相册、外部存储、联系人、短信等权限。保留联网、安装应用查询、网络状态、唤醒锁、前台服务，以及仅声明的相机/麦克风权限。主程序仅为地图的「我的位置」声明可选前台精确和大致定位，不声明后台定位或全局模拟定位。
2. 原版存储代码放行真实 DCIM/Pictures 的逻辑在指定图片模式下不执行；外部存储常见路径全部重定向到当前分身的私有 spaces 目录。原版的 VESCAPE 文件路径绕行也关闭。
3. native 库缺失、native 重定向调用抛错或私有目录创建失败时，分身启动抛错，不继续使用真实相册。底层 native 函数不能反馈所有 hook 的完整性，因此这仍需实机探针验证。
4. 真实 MediaStore 读调用被替换为本地副本查询/只读打开；读写批处理、云相册等未支持的调用不回落到真实 provider。
5. 除设置 provider 和容器自身 Binder/stub 通信 provider 外，其他外部 provider 的数据操作被拒绝。这可能使系统文件选择、下载管理器和部分第三方 SDK 功能不可用。
6. GET_CONTENT、OPEN_DOCUMENT、PICK、PICK_IMAGES（含 chooser 包装）转到不对外导出的已授权图片选择器。目录选择及外部 content/file 查看被拒绝。批量启动中包含这些入口时整批拒绝。常见 PendingIntent 图片选择入口也会重定向。
7. 向分身返回的“图片可读/已配置虚拟定位可用”权限状态是容器内部能力，不会修改手机系统权限。主程序可在用户主动授权后获取手机位置。已覆盖的分身定位代理在未配置位置时返回空值，无法保证所有 SDK 都使用这些接口。
8. 原版对外公开的内部 Chooser/Resolver/Shortcut Activity 改为不导出；任务服务仍使用 Android 的 `BIND_JOB_SERVICE` 限制。

## 兼容性边界

- MediaStore 常见图片列表、按 URI ID 读取、`_id = ?` 查询、同步/异步 MIME 查询、只读文件及 asset 打开有实现。复杂 SQL、缩略图表、删除、保存新媒体、云图库和视频库不属于已实现功能。复杂 SQL 目前返回此分身的全部授权图片，不执行任意 SQL。
- 图片选择器只选择已导入副本，不能在分身内直接打开真实相册。需要添加图片时回宿主导入。
- Android 新版本或 HyperOS 更新可能改变系统调用入口。不能由“编译成功”推断目标 App 的相册、相机或上传功能已经工作。
- 所有文件共享宿主 UID，不是独立 Android 用户、SELinux 域或密码学隔离。系统权限限制能保护没有授权给宿主的真实相册；用户临时授予宿主的内容和宿主私有数据不构成对恶意 guest 的安全边界。

## 必须在目标手机完成的验收

1. 手机真实相册放图片 R；分身 A 只导入 A.jpg；分身 B 只导入 B.jpg。
2. 分别使用系统 MediaStore 查询、自定义相册列表、GET_CONTENT 和 Android Photo Picker 验证：A 只能看到 A.jpg，B 只能看到 B.jpg，二者均不能看到 R。
3. 用 A 的虚拟 URI 在 B 查询/打开，必须失败。构造真实媒体 ID、文件 URI、文档 URI、路径穿越和目录外符号链接均不得返回真实照片。
4. 关闭并重启宿主、重启手机、删除一个分身后，重新确认图片列表没有互串；确认真实照片仍存在。
5. 在“跨越运力”实际上传入口验证已授权图片可正常预览和上传。系统文件选择、缩略图或 SDK 接口不兼容时需要进一步适配，不能把上传失败当成已完成。
6. 使用两份探针及跨越运力验证位置回调的 userId 彼此独立；在系统设置确认宿主没有全相册或全文件权限，分别验证拒绝和授予前台定位时的表现。

本文件记录实现与待执行验收，不表示这些实机测试已经通过。

## 构建产物权限检查

APK 构建后执行 `python tests/check-privacy.py`，检查实际合并 Manifest，防止库依赖重新引入相册/位置等敏感权限，或意外导出图片/容器组件。`--source` 仅检查当前源码声明，不覆盖依赖合并结果。该检查通过仍不能证明运行时 hooks 有效。

参考：[AOSP ContextImpl](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android14-release/core/java/android/app/ContextImpl.java)、[AOSP PermissionManager](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android14-release/core/java/android/permission/PermissionManager.java)。
