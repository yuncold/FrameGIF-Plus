# 构建与签名

## 目录结构

| 目录 | 内容 |
| --- | --- |
| `app/src/main/` | [界面](../app/src/main/java/com/yuncold/framegifplus/ui/FrameGifApp.kt)、[编辑器](../app/src/main/java/com/yuncold/framegifplus/editor/EditorScreen.kt)、[转码引擎](../app/src/main/java/com/yuncold/framegifplus/engine/GifEngine.kt)和[任务队列](../app/src/main/java/com/yuncold/framegifplus/queue/ConversionQueue.kt) |
| `app/src/test/` | 动图时间轴、预览定位、导出参数、视频信息缓存、批量编辑和动效的 JVM 单元测试 |
| `qa/` | [合成视频与 GIF 转换测试](../qa/check_media.py)、[安装包检查](../qa/check_apk.py)和[源码打包](../qa/source_zip.py) |
| `artwork/` | [图标源文件](../artwork/framegif.svg)、预览和生成脚本 |
| `docs/` | 构建指南、[验收报告](ACCEPTANCE.md)和第三方组件声明 |
| `.github/workflows/` | [自动检查](../.github/workflows/ci.yml)和[标签发布](../.github/workflows/release.yml) |

## 普通开发环境

1. 使用本地工程或解压源码 ZIP，在 Android Studio 中打开项目根目录，目录应直接包含 `settings.gradle` 和 `gradlew`。选择兼容 Android Gradle Plugin 8.11.1 的 Android Studio，将 Gradle JDK 指向 JDK 17。
2. 通过 SDK Manager 准备 Android SDK Platform 36 与 Build Tools 35.0.0。Android Studio 通常会生成指向本机 SDK 的 `local.properties`，命令行也可配置 `ANDROID_HOME`。首次构建需要访问 Gradle、Google Maven、Maven Central 和 GitHub Releases。项目不依赖系统安装的 FFmpeg 或 NDK。
3. 使用工程自带 Gradle Wrapper 8.13。Windows 用 `gradlew.bat` 替换下文的 `./gradlew`。如果解压工具未保留执行位，可先执行 `chmod +x gradlew`。

```sh
./gradlew :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
./gradlew :app:assembleDebug
```

Release 输出到 `app/build/outputs/apk/release/app-<abi>-release-unsigned.apk`，调试版输出到 `app/build/outputs/apk/debug/app-<abi>-debug.apk`。将 `<abi>` 换成 `arm64-v8a` 或 `x86_64`。测试 XML 在 `app/build/test-results/testReleaseUnitTest/`，HTML 报告在 `app/build/reports/tests/testReleaseUnitTest/`。

项目使用 Groovy Gradle DSL，Kotlin 与 Compose 编译插件 2.2.21，JVM 目标 17，Compose UI 1.9.5、Material 3 1.5.0-alpha08，目标 SDK 36、最低 SDK 29。启用 Material 3 Expressive 实验 API，升级依赖后需检查组件和主题兼容性。使用 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 可列出实际依赖树。

## 链接下载组件

app/online.gradle 在构建前校验项目依赖。项目内 .cache/runtime.aar 来自 Maven Central 的 youtubedl-android 0.18.1，只提取 Python 3.12.11、Python 运行库和 QuickJS 2025-04-26。项目内 .cache/yt-dlp 来自 GitHub 的 yt-dlp 2026.12.12 官方通用 ZIP 应用，包含 EJS 0.9.0。两者的 SHA-256 都固定在脚本中。生成文件在 app/build/generated/online/，不额外引入 FFmpeg。首次构建请联网，文件缺失时不要使用 --offline。下载相关许可见 [ONLINE.txt](ffmpeg/ONLINE.txt)。

执行构建后，可用 Python 3.11+ 运行 `python -IB qa/check_online.py`，设置 FFMPEG 和 FFPROBE 指向对应主机程序。脚本在项目缓存中生成合成素材，模拟网站响应，用真实内核选择并下载分轨，再用主机 FFmpeg 合并验证声音和导出。

运行 `python -IBS qa/check_proxy.py` 可在本机验证六种代理协议，需要 OpenSSL 3 命令行程序，可用环境变量 `OPENSSL` 指定路径。测试在 `.cache/qa/` 下生成临时证书，使用随机测试密码和回环服务器。测试结束后移除临时文件，无需导入证书或提供真实代理。这些主机测试没有覆盖 Android Keystore 和实机触控。

## 发布签名

Plus 应用 ID 为 `com.yuncold.framegifplus`。在 Android Studio 中选 Build → Generate Signed App Bundle or APK → APK，选择 `app` 与 `release`，使用你自己保管的签名密钥。保持 v2、v3 签名并妥善保存密钥，避免在仓库、共享文件夹、命令历史中存放私钥或密码。交付的已签名 APK 可直接安装，源码 ZIP 不含发布私钥。自签版本的签名若不同，Android 会拒绝覆盖安装。当前 Debug 和 Release 都使用 Plus 包名。调试签名与正式签名不同时无法互相覆盖，两者均可与原版共存。

发布版启用 R8、资源缩减、DEX 和原生库压缩。安装时由 Android 解压对应架构的原生库。FFmpegKit 的 JNI 入口和回调保留规则在 `app/proguard-rules.pro`，授权资源由 `app/src/main/res/raw/framegif_keep.xml` 保留。

先构建 Release，在项目根目录运行以下检查。需准备 Android SDK、JDK 17 和 Python 3.10+。脚本检查版本、ABI、权限、DEX、JNI 名称、许可证和 ELF 对齐。权限校验精确匹配包含 INTERNET 在内的许可清单，检查文字分享入口、两个私有前台服务、内核摘要及 Python ZIP 内的原生库。SDK 通过 `ANDROID_HOME` 指定，默认使用项目内 `.tools/android-sdk`。Java 依次从 `JAVA_HOME`、项目内 `.tools/jdk17` 和 PATH 查找。Windows 可将示例中的 `python3` 换成 `python`。

签名模式还会检查 v2 与 v3，可用 `--certificate` 指定预期证书 SHA-256。执行示例前请替换 `<version>` 和 APK 路径。

```sh
python3 qa/check_apk.py --unsigned --abi arm64-v8a
python3 qa/check_apk.py --unsigned --abi x86_64
python3 qa/check_apk.py --abi arm64-v8a --tag 'v<version>' 'dist/FrameGIF-Plus-<version>-arm64-v8a.apk'
python3 qa/check_apk.py --abi x86_64 --tag 'v<version>' 'dist/FrameGIF-Plus-<version>-x86_64.apk'
```

## GitHub Actions

测试版统一使用 `X.Y.Z-pre.N`，按序递增并发布为 GitHub Pre-release。正式版使用 `X.Y.Z`，待测试确认后单独发布。每次发行都要递增 `versionCode`，并沿用同一份发布签名以支持覆盖安装。

工作流在 [FrameGIF Plus 的 Actions 页面](https://github.com/yuncold/FrameGIF-Plus/actions)运行，仓库中不保存签名密钥。

- [Android CI](../.github/workflows/ci.yml) 在分支推送和 PR 时运行，也支持手动触发。校验 Wrapper 和源码包后运行单元测试、Lint 与 Release 构建，逐个检查两个 ABI。报告和未签名 APK 作为 Actions 构件保留 7 天。
- [Release](../.github/workflows/release.yml) 在推送正式版或预发布标签时复用上述检查，核对标签与 APK 版本。通过后创建草稿，形如 `v1.0.0-pre.1` 的标签会标记为预发布。只有创建草稿的任务有仓库写权限，不执行项目构建脚本。
- 在本地为两个 APK 签名，用上面的命令检查后再把签名包上传到草稿并发布。不要把未签名构件当作安装包，也不要将密钥、口令或签名配置提交到仓库。

## 媒体验证与复用工具

```sh
python3 qa/check_media.py
python3 artwork/render_icon.py
python3 qa/source_zip.py --check
python3 qa/source_zip.py
```

- 媒体测试用 Python 3.10+、JDK 17、Kotlin 2.x 命令行编译器，以及支持 `libx264`、`libvpx-vp9`、FFV1、MPEG-4、MJPEG、GIF、PNG 和 lavfi 的 FFmpeg 7 或 8。可通过 `JAVA`、`KOTLINC`、`FFMPEG` 分别指定可执行文件路径。只读当前工程生产代码，在 `.cache/qa/media-*/` 生成独立的合成素材、实测动图和 `results.json`。主机测试不连接手机。
- 图标脚本校验 SVG 与 Android 前景路径并重新生成 PNG。源码 ZIP 入口采用允许清单，核验 Gradle Wrapper、预编译 AAR、合成测试样本、压缩包 CRC 和解压字节一致性。`--check` 在内存检查，去掉该选项会在 `dist/` 生成带内容摘要的 `FrameGIF-Plus-<版本>-source-*.zip`，根目录为 `FrameGIF-Plus/`。发行私钥、口令、本地 SDK、构建缓存、原始截图、日志、APK 均不纳入源码 ZIP。

## 替换 FFmpeg

日常构建使用[项目内 AAR](../app/libs/framegif-plus-ffmpegkit-8.1.9.aar)。它包含 FFmpegKit Min 8.1.9 原有的 Java、JNI 和架构检测接口，以及为 Plus 编译的七个 FFmpeg 8.1.4 动态库。原 Maven 依赖间接提供的 smart-exception-java 0.2.1 改为显式引入。

[构建脚本](../tools/ffmpeg/build.sh)沿用普通版的本地协议、输入容器、视频解码、旋转和 GIF 调色板滤镜。只启用 GIF 与 PNG 编码器。Plus 额外保留 MP4 封装、常用音轨解析和 AAC 位流处理，分轨合并和 TS 转 MP4 直接复制原始流。两个 ABI 均启用 LTO、链接器回收和 16 KiB 对齐。libavutil 中的文件回调注册接口供 FFmpegKit 初始化使用。

1. 手动运行 [FFmpeg libraries](../.github/workflows/ffmpeg.yml)，按 ABI 将产物解压到 `build/native/jni/<abi>/`，核对各自的 SHA256SUMS。也可以准备 Linux x86_64、NDK r27c、C 编译器、GNU Make、NASM 和 Python 3，使用以下命令自行编译。输出目录需为新目录。

```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
curl -fLO https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz
for abi in $(python3 -c "import runpy; print(*runpy.run_path('tools/ffmpeg/package_aar.py')['ABIS'])"); do
  bash tools/ffmpeg/build.sh ffmpeg-8.1.4.tar.xz build/native "$abi"
done
```

2. 从 [Maven Central](https://repo.maven.apache.org/maven2/dev/ffmpegkit-maintained/ffmpeg-kit-min/8.1.9/) 下载原版 AAR。运行 `python3 tools/ffmpeg/package_aar.py ffmpeg-kit-min-8.1.9.aar build/native/jni build/rebuilt.aar`。脚本校验上游文件摘要，完整步骤见[打包脚本](../tools/ffmpeg/package_aar.py)。
3. 在 `app/build.gradle` 中将文件依赖改为新 AAR，保留[组件许可](ffmpeg/NOTICE.txt)，重新构建并使用自己的证书签名。也可以换回上游 Maven 构件。发布自编译版本时需要同步维护源码包的二进制摘要和 APK 动态库检查清单。

[Android 原生测试](../.github/workflows/native-smoke.yml)在 Android 15 x86_64 模拟器上运行独立测试包，覆盖分轨合并、TS 封装、音视频轨道检查、GIF 导出与再编辑、代理认证和 Android Keystore。五个测试样本均由合成素材生成，仅包含在测试包中。测试代理监听本机回环地址，使用临时随机密码并返回 HTTP 407，不联系真实代理或测试站点。
