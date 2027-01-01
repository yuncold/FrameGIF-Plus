<p align="center">
  <img src="artwork/framegif.png" width="96" height="96" alt="FrameGIF Plus 图标">
</p>

<h1 align="center">FrameGIF Plus</h1>

<p align="center">在 Android 上把视频剪成 GIF。可以从相册选，也可以先保存一条链接里的原片，等有空再剪。</p>

<p align="center">
  <a href="https://github.com/yuncold/FrameGIF-Plus/releases/tag/v1.0.0-pre.3"><img alt="1.0.0-pre.3 预发布" src="https://img.shields.io/badge/1.0.0--pre.3-预发布-F44986?style=flat-square"></a>
  <img alt="Android 10 及以上" src="https://img.shields.io/badge/Android-10%2B-278259?style=flat-square">
  <a href="LICENSE"><img alt="GPL-3.0-only" src="https://img.shields.io/badge/license-GPL--3.0--only-645596?style=flat-square"></a>
</p>

<p align="center">
  <strong><a href="https://github.com/yuncold/FrameGIF-Plus/releases/download/v1.0.0-pre.3/FrameGIF-Plus-1.0.0-pre.3-arm64-v8a.apk">下载 Android 手机安装包</a></strong> ·
  <a href="https://github.com/yuncold/FrameGIF-Plus/releases">所有版本</a> ·
  <a href="docs/USAGE.md">使用指南</a> ·
  <a href="docs/BUILD.md">从源码构建</a> ·
  <a href="https://github.com/yuncold/FrameGIF-Plus/issues">反馈问题</a>
</p>

<p align="center">
  <img src="docs/screenshots/plus-home.webp" width="31%" alt="FrameGIF Plus 创作首页，可选择本地素材或从链接导入">
  <img src="docs/screenshots/plus-downloads.webp" width="31%" alt="下载页，可粘贴分享文案、解析链接和打开已保存的原片">
  <img src="docs/screenshots/plus-queue.webp" width="31%" alt="转换队列，同一段视频导出为两种大小的 GIF">
</p>

<p align="center"><sub>FrameGIF Plus 实机截图 · 创作首页　/　链接下载　/　转换队列</sub></p>

## 下载与安装

**当前测试版为 v1.0.0-pre.3。** 适用于 Android 10 及以上的 64 位设备。一般手机选择第一项，只需安装一份 APK。

| 设备 | 已签名安装包 |
| --- | --- |
| 大多数 Android 手机、平板和 ARM 模拟器 | [ARM64 · arm64-v8a](https://github.com/yuncold/FrameGIF-Plus/releases/download/v1.0.0-pre.3/FrameGIF-Plus-1.0.0-pre.3-arm64-v8a.apk) |
| x86_64 模拟器及兼容设备 | [x86_64](https://github.com/yuncold/FrameGIF-Plus/releases/download/v1.0.0-pre.3/FrameGIF-Plus-1.0.0-pre.3-x86_64.apk) |

安装包校验值见 [预发布页](https://github.com/yuncold/FrameGIF-Plus/releases/tag/v1.0.0-pre.3)。Plus 的包名是 `com.yuncold.framegifplus`，可以和 [FrameGIF](https://github.com/yuncold/FrameGIF) 同时安装。早期本地测试包与公开包的签名不同，切换前请先备份需要保留的文件和记录。

## Plus 多了什么

| 想做什么 | 在 Plus 里怎么做 |
| --- | --- |
| 从链接取素材 | 在其他应用分享给 FrameGIF Plus，或在「下载」粘贴链接。确认解析后，可查看站点提供的封面、标题、时长、清晰度和预估大小。 |
| 现在保存，以后再剪 | 点「直接下载」。下次打开「下载 → 已下载」，点原片就能播放、查看详情、分享或再次编辑。视频原件保留可用音轨。 |
| 中断后继续下载 | 在「下载」点「继续下载」。如果站点支持续传，应用会尝试接着下载。应用进程结束或链接过期后需要重新解析。 |
| 直接做成 GIF | 点「下载并编辑」进入编辑器。需要留底时勾选「同时保存原文件」。下载和 GIF 转换分开排队，支持后台进度、取消与重试。 |
| 对比不同导出效果 | 在「队列」和「作品」查看分辨率、总帧数、帧率和最大色数。设置目标体积后，可对照成品实际采用的参数。 |
| 配置下载代理 | 在「设置 → 链接与下载」选择 HTTP、HTTPS、SOCKS4 / 4a 或 SOCKS5 / 5h。默认关闭，可选认证。点「测试连接」可在保存前查看延迟。[查看配置方法](docs/USAGE.md#下载代理) |
| 管理解析内核 | 可手动检查、更新或恢复内置的 yt-dlp 内核。 |

只需离线编辑时，也可以选用体积更小的 [FrameGIF 普通版](https://github.com/yuncold/FrameGIF/releases)。

## 本地编辑

<details>
<summary>查看本地编辑流程（FrameGIF 普通版 1.0.4 实机截图）</summary>

<p align="center">
  <img src="docs/screenshots/home.webp" width="30%" alt="创作首页">
  <img src="docs/screenshots/trim.webp" width="30%" alt="预览原片和截取片段">
  <img src="docs/screenshots/queue.webp" width="30%" alt="转换队列">
</p>

<p align="center">
  <img src="docs/screenshots/playback.webp" width="30%" alt="播放方向、倍速与循环次数" valign="top">
  <img src="docs/screenshots/quality.webp" width="30%" alt="画质、调色与目标体积" valign="top">
  <img src="docs/screenshots/works.webp" width="30%" alt="我的作品" valign="top">
</p>

</details>

- **截取和裁剪**　拖动手柄选择片段，也能输入精确到毫秒的时间。支持自由裁剪、锁定比例和指定尺寸。
- **播放与画质**　支持正放、倒放、往返、0.1–8 倍速和循环次数。可调整帧率、色数、调色板与抖动，或直接设定目标体积。
- **批量和再编辑**　视频和 GIF 可以混合导入，批量同步参数。作品可重新编辑，导出会另存一份 GIF。

## 快速上手

1. 在「创作」中选择视频或 GIF，可多选。在「截取」中拖动两个手柄，点播放键预览选段。
2. 在「画面」里裁剪、设置宽度，按需调整「播放」和「画质」。第一次可以试试 **3–5 秒、宽 480 像素、12 帧/秒**。
3. 点「导出 GIF」，在「队列」中查看进度。成品保存在 `Pictures/FrameGIF-Plus/`，也可以在「作品」中分享。

想让动图更小，建议先缩短片段或降低宽度，再设定目标体积。更多参数和批量同步方法见[使用指南](docs/USAGE.md)。

## 文件与隐私

- 本地编辑、预览和导出可离线完成。自动识别剪贴板仅在应用回到前台并获得焦点时触发，可在设置中关闭。确认解析前不会请求该链接或封面。
- 链接功能会访问目标站点、媒体和封面服务。仅支持部分无需登录的公开内容，实际可用性受站点、地区和网络影响。请只下载有权使用的素材。
- 视频原件保存在 `Movies/FrameGIF-Plus/`，GIF 原件和导出的作品保存在 `Pictures/FrameGIF-Plus/`。移除记录不会删除相册中的文件。未勾选保留原件的临时素材不作为下载历史保存。
- 内置 [yt-dlp](https://github.com/yt-dlp/yt-dlp) 2026.12.12。手动更新时从官方发布页获取内核，核对 SHA-256 并测试启动，支持恢复内置版本。

## 从源码构建

使用 JDK 17、Android SDK Platform 36、Build Tools 35.0.0 和项目自带的 Gradle 8.13 Wrapper。首次构建需要联网下载固定版本的依赖。Windows 下把 `./gradlew` 换成 `gradlew.bat`。

```sh
git clone https://github.com/yuncold/FrameGIF-Plus.git
cd FrameGIF-Plus
./gradlew :app:assembleDebug
./gradlew :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
python3 qa/source_zip.py --check
```

`app/src/` 包含应用与单元测试，`qa/` 包含媒体回归和安装包校验脚本，`artwork/` 保存图标源文件，`docs/` 提供使用、构建与组件说明。调试包输出到 `app/build/outputs/apk/debug/`，Release 构建需自行签名。详细步骤见[构建与签名](docs/BUILD.md)和 [Android CI](.github/workflows/ci.yml)。

## 反馈问题

请在 [Issues](https://github.com/yuncold/FrameGIF-Plus/issues) 提供应用版本、手机型号、Android 版本、复现步骤及错误提示。下载问题请注明站点、链接类型和代理协议。请隐去代理地址、用户名、密码、访问参数、Cookie 和私人文件名。

## 许可证

Copyright © 2026 yuncold

FrameGIF Plus 沿用原版的 [GNU General Public License v3.0 only](LICENSE)（`GPL-3.0-only`）。应用内可在「设置 → 开源许可 → FrameGIF Plus 项目」查看许可全文。

链接解析与下载使用 [yt-dlp](https://github.com/yt-dlp/yt-dlp) 和 [yt-dlp-ejs](https://github.com/yt-dlp/ejs)，两者的项目代码采用 [Unlicense](https://github.com/yt-dlp/yt-dlp/blob/master/LICENSE)。内置发行文件还包含 astring（MIT）和 meriyah（ISC）。各组件的版本、版权和许可全文见[下载组件声明](docs/ffmpeg/ONLINE.txt)，也可在应用内打开「设置 → 开源许可 → 下载组件与许可」查看。

本项目还使用 Kotlin、Jetpack Compose、Material 3、[FFmpegKit Min 8.1.9](https://repo.maven.apache.org/maven2/dev/ffmpegkit-maintained/ffmpeg-kit-min/8.1.9/) 的 Java 与 JNI 接口，以及[为 Plus 编译的 FFmpeg 8.1.4](tools/ffmpeg/build.sh)。第三方组件保留各自的许可，详见[组件声明与重新链接说明](docs/ffmpeg/NOTICE.txt)、[LGPL v3](docs/ffmpeg/LGPL-3.0.txt) 和 [BSD 三条款](docs/ffmpeg/BSD-3-Clause.txt)。
