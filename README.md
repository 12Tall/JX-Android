# JX Android 0.1.1

在 Android 8.0（API 26）及以上设备上离线编辑、检查、运行和编译 [JX](https://github.com/12Tall/JX/tree/v0.8.0)。应用内置 JX v0.8.0，启动和使用语言服务无需下载工具链。应用不请求网络或存储权限，文件交换使用 Android 系统文件选择器和 FileProvider。

首次打开后，点击顶部运行键运行 `Hello/hello.jx`。在左侧抽屉选择 `Sum/main.jx` 可试用跨文件导入，运行结果为 `42`。

## 使用

- 工作区位于应用私有的 `filesDir/workspace`。在抽屉点选目录，再新建或导入单个 `.jx` 文件。再次点选该目录可回到根目录。新建项目文件夹和导入目录以工作区根目录为起点。重命名、删除、导出、分享当前文件在更多菜单中。
- 编辑器自动保存，切换文件、进入后台、运行和编译前也会保存。文件同名时提示冲突。删除需要确认。应用禁用备份，卸载前请导出重要源码。
- 语言服务通过标准输入输出交换 JSON-RPC 消息。点击诊断跳转，输入 `.` 请求补全。在更多菜单中可手动补全、查看光标处的悬停信息、跳转定义、格式化全文或重启服务。文件重命名不会更新引用，未实现符号重命名。
- 点击底栏切换或收起输出、诊断和编译面板。运行使用当前文件所在目录作为工作目录。可逐行发送输入，并用 EOF 关闭输入。超时默认 30 秒，可选 10 秒、120 秒或不限。输出保留末尾最多 1 MiB、5000 行。离开应用会停止当前任务和语言服务。
- 编译可生成 C11 源码、可选的头文件，或实验性的 Linux ARM64 程序。产物在缓存中，需及时导出或分享，不能在应用内执行。后端只支持 JX 的部分语法，详见 [JX 手册](https://github.com/12Tall/JX/blob/v0.8.0/docs/manual.md)。
- 设置支持跟随系统、浅色和深色主题，以及编辑器字号。界面随系统选择中文或英文。

## 限制

- 只运行可信代码。工作区管理器检查路径和符号链接，但 JX 子进程与应用拥有相同的 Android 身份。JX 文件操作可访问应用有权访问的其他文件。Android 版的 `runProcess` 返回 `Unsupported`。
- 目录导入只复制 UTF-8 编码的 `.jx` 文件，每个导入文件上限 2 MiB，最多遍历 32 层目录。空目录不保留。语言服务单条消息上限 16 MiB。
- Release 仅含 `arm64-v8a`。Debug 还含 `x86_64`，便于模拟器测试。没有 32 位版本。

## 从源码构建

以下步骤适用于 Linux x86-64。准备 JDK 17、Android SDK 36、Build Tools 36.0.0、NDK 28.2.13676358、Rust 1.100.0、Git 及常用构建工具。设置 `JAVA_HOME` 和 `ANDROID_HOME`，如指定 `ANDROID_NDK_HOME`，请指向上述 NDK。首次构建需要获取 Gradle 和 Maven 依赖。

```sh
git submodule update --init --recursive
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew assembleDebug assembleRelease
```

Gradle Wrapper 9.9.4 校验发行包的 SHA-256。Android Gradle Plugin 9.5.3 在构建前调用 `scripts/build-jx.sh`，从固定的子模块提交导出源码并应用 `patches/*.patch`。脚本在 `build/jx/<ABI>/` 下交叉编译，将可执行文件放入 `jniLibs/<ABI>/libjx.so`。应用只从安装时解压的 `nativeLibraryDir` 启动它。补丁涉及时钟、随机源、非阻塞文件打开和两条禁止覆盖的原子发布路径。无需修改子模块工作区。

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

脚本依次运行 JVM 测试、Lint，并在 adb 检测到在线设备时运行设备测试。设备测试使用 Debug APK，在应用沙箱内检查原生工具、LSP、编译产物、示例、停止和超时等行为。Compose 测试通过文件抽屉打开多文件示例并检查运行输出。建议使用专用测试设备，Gradle 的设备测试会安装和卸载测试应用。

可用 SDK 中的 `aapt2 dump permissions` 检查 APK 权限，用 NDK 中的 `llvm-readelf -lW` 检查每个 ABI 的 `libjx.so`，所有 LOAD 段的 Align 应至少为 `0x4000`。AndroidX 合并的清单会包含应用专属的 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`。

## 第三方组件

- [JX v0.8.0](https://github.com/12Tall/JX/tree/v0.8.0) 采用 [MIT 许可证](https://github.com/12Tall/JX/blob/master/LICENSE)。该文件在 v0.8.0 发布后加入。
- [Sora Editor 0.24.6](https://github.com/Rosemoe/sora-editor) 使用 [LGPL-2.1 或更高版本](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)。0.24.7 的 AAR 要求 compileSdk 至少为 37，本项目保留 compileSdk 36。可从 [Maven Central](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.6/) 取得对应源码，在 `app/build.gradle` 中替换编辑器依赖后重新构建。
- AndroidX（包括 Jetpack Compose、Material 3、DocumentFile）、Kotlin、kotlinx.coroutines 和 Gradle 使用 Apache-2.0。Rust 标准库采用 MIT 或 Apache-2.0。

## 许可证

JX Android 自身的代码采用 [MIT 许可证](LICENSE)。第三方组件沿用各自的许可证，全文可在应用的“关于”中查看。
