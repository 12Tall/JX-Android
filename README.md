# JX Android 0.9.0

在 Android 8.0（API 26）及以上设备上离线编辑、检查、运行和编译 [JX](https://github.com/12Tall/JX/tree/v0.10.0)。应用内置 JX v0.10.0，启动和使用语言服务无需下载工具链。文件交换使用系统文件选择器和 FileProvider，无需存储权限。

应用申请 INTERNET 权限，只为检查更新访问 GitHub。此外，只有你运行的 JX 程序使用 `std.net` 时才会联网。启动时默认在后台检查预发布版，检查成功后 24 小时内不再检查，失败则下次启动重试，可在设置关闭。“关于”可立即检查。新版提示可忽略或用浏览器打开发布页，应用不下载安装包。

首次打开后，点击顶部运行键运行 `Hello/hello.jx`。在左侧抽屉选择 `Sum/main.jx` 可试用跨文件导入，运行结果为 `42`。

## 使用

- 在抽屉中点选目录后可新建或导入单个文件，再点该目录回到根目录。长按文件或文件夹可重命名、删除，长按文件夹还可导出 ZIP。删除文件夹会删除其中全部内容。更多菜单可添加 11 个独立示例到 `Examples/`，已有文件不覆盖。
- 编辑时自动保存，切换文件、进入后台、运行和编译前也会保存。底部两行按键等宽，固定键在两端，中间可横滑：上排是撤销、重做、Home、代码符号、End、回车，下排是 Tab、Ctrl、Shift、方向盘和更多符号。Ctrl 和 Shift 只作用于下一个面板按键，例如 Shift 加方向键选择文字。更多菜单提供普通文本查找与替换、跳到行、多行注释和工作区查找。工作区查找可选区分大小写，每个匹配行显示一次，最多 500 条。在结果中可将全部匹配替换为新文本，包括未显示的匹配，确认处数和文件数后才写入，中途失败则全部恢复。设置可调主题、字号和自动换行。
- 编辑时自动提示匹配的名字，光标后的灰色文字是预测的后续代码，点 ⇥ 按钮或 Tab 接受，继续输入即忽略，可在设置关闭。预测只根据当前文件离线生成，不使用 AI 模型，也不上传代码。点击诊断可跳转。更多 → 语言服务可查看悬停信息、跳转定义、手动补全、格式化、重命名符号、查找引用、查看文件大纲或重启服务。引用和重命名限于当前文件及服务识别的依赖，撤销只影响当前编辑器。重命名文件或文件夹时，会同步更新工作区内指向它的导入路径，注释和普通字符串不变。
- 更多 → 运行参数按文件保存，重命名后沿用。默认和安全检查模式可传程序参数，如 `"hello world" 42`。协程和隔离任务只填空格分隔的无参入口名，隔离任务可选 1–32 个线程和任务统计。没有 JIT。
- 普通模式逐行发送输入，用 EOF 关闭输入。终端模式支持 UTF-8、颜色、鼠标点击与拖动，点屏幕打开键盘。底部两行按键与编辑器位置一致，另有 Esc、Alt、数字、^C 和粘贴，Ctrl、Shift、Alt 作用于下一键。方向盘可拖动，按住一侧连发，轻点展开四个大箭头。更多 → 交互式 JX 边输入边在下一行提示名字，并用灰色显示预测，在行尾用方向盘向右接受。也可用 Tab 补全、方向键编辑、`.exit` 退出。终端保留当前屏，最多 240×100 格。
- 运行目录为文件所在目录。普通模式超时默认 30 秒，可选 10 秒、120 秒或不限。终端模式和交互式 JX 不限时。离开应用会停止任务和语言服务。
- 在终端运行 `dashboard.jx`，用 Tab、方向键、b 操作，按 q 退出。用协程入口 `server client compute` 运行 `loopback.jx`。`snapshot.jx` 演示 SQLite 快照、gzip 和 SHA-256，无需 Python。
- 底栏可切换或收起输出、诊断和编译面板。输出保留末尾最多 1 MiB、5000 行，可复制或清空。编译可生成 C11 源码、可选头文件，或实验性的 Linux ARM64 程序，后者可勾选“禁止内存分配”，在编译时拒绝会分配托管内存的代码。缓存产物需及时导出或分享，不能在应用内执行。后端仅支持部分语法，详见 [JX 手册](https://github.com/12Tall/JX/blob/v0.10.0/docs/manual.md)。

## 文件交换与限制

- 工作区在应用私有目录，卸载前请从抽屉导出 ZIP。ZIP 保存所选目录下的 .jx 文件及相对路径，不含设置、参数和空目录。导入时以压缩包去掉扩展名后的名称新建文件夹，同名不覆盖。也可导入系统目录。导入只保留 UTF-8 的 .jx 文件，单文件最多 2 MiB。
- ZIP 导入最多 2000 个文件、32 层目录，解压总量最多 64 MiB，跳过的文件也计入上限。为限制临时存储和内存占用，压缩包最多 96 MiB，条目名合计最多 8,388,608 个 UTF-16 单元。超限或路径不合法时整包拒绝。
- 从文件管理器打开或分享 .jx 或纯文本文件，确认后复制到工作区根目录，自动追加缺失的 `.jx` 后缀并避开重名。仅接收其他提供方的 `content:` 文件链接，不接收直接分享的文字。
- 只运行可信代码。JX 与应用拥有相同的 Android 身份，能访问应用有权访问的其他文件。`runProcess` 用空环境直接执行指定路径，受 Android 沙箱限制。网络支持 TCP、UDP、明文 HTTP 和 WebSocket，域名解析与 Web 接口限同步 VM。语言服务单条消息上限 16 MiB。
- Release 仅含 `arm64-v8a`。Debug 包名加 `.debug`，还含 `x86_64`，可与发布版并存。没有 32 位版本。

## 从源码构建

以下步骤适用于 Linux x86-64。准备 JDK 17、Android SDK 36、Build Tools 36.0.0、NDK 28.2.13676358、Rust 1.100.0、Git、curl、unzip、sha256sum。设置 `JAVA_HOME` 和 `ANDROID_HOME`，如指定 `ANDROID_NDK_HOME`，请指向上述 NDK。首次构建需要获取 Gradle 和 Maven 依赖。

```sh
git submodule update --init --recursive
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew assembleDebug assembleRelease
```

Gradle Wrapper 9.9.4 校验发行包的 SHA-256。Android Gradle Plugin 9.5.3 在构建前调用 `scripts/build-jx.sh`，从固定的子模块提交导出源码并应用 `patches/*.patch`。脚本在 `build/jx/<ABI>/` 下交叉编译，将可执行文件放入 `jniLibs/<ABI>/libjx.so`。应用只从安装时解压的 `nativeLibraryDir` 启动它。首次构建还会从 sqlite.org 下载 SQLite 3.55.0 amalgamation 到 `build/`，每次编译前核对固定 SHA-256，静态编入程序并禁用扩展加载。无需修改子模块工作区。

APK 位于 `app/build/outputs/apk/` 的 `debug` 和 `release` 子目录。Release 启用 R8，默认生成未签名的 `app-release-unsigned.apk`。需要签名时，使用以下任一方式提供完整配置，密钥库和配置文件都应放在仓库外。

| 环境变量 | properties 键 |
| --- | --- |
| `JX_STORE_FILE` | `STORE_FILE` |
| `JX_STORE_PASSWORD` | `STORE_PASSWORD` |
| `JX_KEY_ALIAS` | `KEY_ALIAS` |
| `JX_KEY_PASSWORD` | `KEY_PASSWORD` |

使用 properties 时设置 `JX_SIGNING_PROPERTIES` 指向该文件。环境变量优先。请使用完整路径。

## 测试

```sh
./scripts/test.sh
# 或分别执行
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
./gradlew connectedDebugAndroidTest
```

脚本依次运行 JVM 测试、Lint，并在 adb 检测到在线设备时运行设备测试。设备测试使用 Debug APK，在应用沙箱内检查原生工具、LSP、编译产物、示例、停止和超时等行为。设备测试使用回环网络和本地更新响应，不请求 GitHub。建议使用专用测试设备，Gradle 的设备测试会安装和卸载测试应用。

可用 SDK 中的 `aapt2 dump permissions` 检查 APK 权限，用 NDK 中的 `llvm-readelf -lW` 检查每个 ABI 的 `libjx.so`，所有 LOAD 段的 Align 应至少为 `0x4000`。AndroidX 合并的清单会包含应用专属的 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`。

## 第三方组件

- [JX v0.10.0](https://github.com/12Tall/JX/tree/v0.10.0) 采用 [MIT 许可证](https://github.com/12Tall/JX/blob/v0.10.0/LICENSE)。
- [Sora Editor 0.24.6](https://github.com/Rosemoe/sora-editor) 使用 [LGPL-2.1 或更高版本](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)。0.24.7 的 AAR 要求 compileSdk 至少为 37，本项目保留 compileSdk 36。可从 [Maven Central](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.6/) 取得对应源码，在 `app/build.gradle` 中替换编辑器依赖后重新构建。
- [SQLite 3.55.0](https://www.sqlite.org/copyright.html) 属公有领域。压缩使用 Android 提供的 libz。
- AndroidX（包括 Jetpack Compose、Material 3、DocumentFile）、Kotlin、kotlinx.coroutines、Gson 和 Gradle 使用 Apache-2.0。Rust 标准库采用 MIT 或 Apache-2.0。

## 许可证

JX Android 自身的代码采用 [MIT 许可证](LICENSE)。第三方组件沿用各自的许可证，全文可在应用的“关于”中查看。
