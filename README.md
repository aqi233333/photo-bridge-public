<p align="center">
  <img src="docs/photobridge.svg" width="88" alt="PhotoBridge 应用图标">
</p>

<h1 align="center">PhotoBridge</h1>

<p align="center">
  <strong>把 Android 手机或平板变成相机的现场工作台</strong><br>
  USB 联机拍摄 · 实时滤镜 · 姿势参考 · 自动回传 · RAW 显影
</p>

<p align="center">
  <img src="docs/platform.svg" alt="Android 9+ · arm64-v8a · Kotlin · Jetpack Compose · GPL-3.0-only" width="478">
</p>

<p align="center">
  <a href="https://github.com/aqi233333/photo-bridge-public/releases/latest"><strong>下载最新版本</strong></a>　·
  <a href="#start">快速上手</a>　·
  <a href="#cameras">相机兼容性</a>　·
  <a href="#build">源码构建</a>
</p>

[![PhotoBridge 横屏编辑器，左侧是冰岛瀑布，右侧是亮度直方图与曲线，下方是项目照片](docs/screenshots/editor.jpg)](docs/screenshots/editor.jpg)

拍摄时，用大屏看构图和曝光。快门按下后，新照片自动回到当前项目。在编辑页调好一张照片，下一张联机拍摄的照片就可以沿用它的调色和预设，美颜参数留在原来的照片上。

<a id="start" name="start"></a>

## 快速上手

**安装**　前往 [GitHub 最新发布页](https://github.com/aqi233333/photo-bridge-public/releases/latest)，在 Assets 中下载以 `arm64-v8a.apk` 结尾的安装包。适用于 Android 9 及以上的 ARM64 设备。也可以[从源码构建](#build)。

**没有相机也能试。** 保存一张[瀑布样片](docs/samples/Falls.jpg)到手机，或直接选用自己的照片。

1. 在首页点击「新建项目」，再打开项目卡片菜单，点击「添加本地照片」。链接导入会保留原文件的位置。
2. 进入编辑页，在「调整」中拖动亮度曲线，长按顶部的对比按钮查看原片。也可以打开「滤镜」，直接试用 11 款内置滤镜。
3. 点击「导出」，选择 JPEG 或 PNG。导出到项目后，可以在 `Pictures/PhotoBridge/Projects/<项目名>/成片/` 找到结果。

### 同一张照片，调整前后

| [原片 · Falls.jpg](docs/samples/Falls.jpg) | [调整曲线后 · JPEG 成片](docs/samples/Falls-Edited.jpg) |
|:---:|:---:|
| [![原片，瀑布下方的岩石处在阴影中](docs/samples/Falls.jpg)](docs/samples/Falls.jpg) | [![PhotoBridge 实际导出的成片，提亮了水雾和岩石](docs/samples/Falls-Edited.jpg)](docs/samples/Falls-Edited.jpg) |

这两张图对应页首截图中的同一次编辑。编辑配方会自动保存，调色和裁剪不会改写原片。

## 联机拍摄

1. 将相机切换到电脑遥控模式，用支持数据传输的 USB 线连接支持 USB 主机模式的手机或平板。
2. 打开项目，进入「实时取景」，点击右上角的连接按钮，按系统提示允许访问 USB 设备。
3. 先试拍一张，确认取景和回传正常。需要包围拍摄或全景拼接时，打开「更多 → 功能拍摄」。

| **[实时取景](docs/screenshots/live-view.jpg)** | **[姿势参考](docs/screenshots/pose-reference.jpg)** | **[实时滤镜](docs/screenshots/live-filter.jpg)** |
|:---:|:---:|:---:|
| [![Sony α7R IV 已连接，取景画面显示九宫格、曝光参数、亮度直方图和最近照片](docs/screenshots/live-view.jpg)](docs/screenshots/live-view.jpg) | [![实时取景中，琥珀黄姿势线稿位于主体左侧，右侧姿势列表高亮显示当前选中的动作](docs/screenshots/pose-reference.jpg)](docs/screenshots/pose-reference.jpg) | [![相同机位下使用 75% 强度的赛博滤镜，右侧显示选中的滤镜，画面中的蓝紫色更鲜明](docs/screenshots/live-filter.jpg)](docs/screenshots/live-filter.jpg) |

- **实时取景**　连接相机后，左侧显示快门、光圈和 ISO，右上角的亮度直方图可以帮助判断曝光。拍完后，从右侧「最近照片」查看回传的照片。
- **姿势参考**　在项目首页打开「设置 → 姿势参考」，导入 PNG、JPG 或 [`.zppose` 姿势包](https://github.com/nolan2628/ZVE10-Plugin)。回到实时取景，点右侧「姿势参考」，从[姿势列表](docs/screenshots/pose-picker.jpg)选择参考图。单指拖动、双指缩放，把参考图移到主体旁边或与主体重合。点「调整」可修改透明度、水平镜像或旋转。**参考图只辅助构图，不会出现在成片里。**
- **实时滤镜**　在右侧「实时滤镜」选中内置滤镜或自己导入的 LUT，取景画面会随之变色。图中使用「赛博」滤镜，强度为 75%。拍摄后，滤镜和强度会写入回传照片的配方，原片保持不变。

### 连接与功能拍摄

| [实时取景 · 连接入口](docs/screenshots/connection.jpg) | [更多 · 功能拍摄](docs/screenshots/capture-modes.jpg) |
|:---:|:---:|
| [![未接相机时的实时取景页，右侧显示连接按钮和最近照片](docs/screenshots/connection.jpg)](docs/screenshots/connection.jpg) | [![功能拍摄菜单，包含全景拼接、曝光包围和双重曝光](docs/screenshots/capture-modes.jpg)](docs/screenshots/capture-modes.jpg) |

左图展示相机接入前的界面。连接后可用的控制项取决于机型、固件和 USB 模式。

| 想拍什么 | 可以这样用 |
|---|---|
| 人像与棚拍 | 叠加姿势参考图，调整位置、透明度和镜像。在取景页预览滤镜或用户 LUT，选中的效果会写入回传照片的配方。 |
| 高反差风景 | 用直方图、斑马纹或伪色判断曝光。曝光包围可拍摄多档曝光，合成前自动对齐轻微手持偏移。 |
| 微距与静物 | 对焦包围逐步改变焦点，再用景深合成扩大清晰范围。 |
| 全景与双重曝光 | 分段拍摄相互重叠的画面并拼接，或用第一张照片辅助第二张构图，拍完自动混合。 |
| 月面与星空 | 连续拍摄并保留原片，在编辑页对齐、堆栈。也可导入相机拍好的像素位移序列进行离线合成。 |

## 图片编辑

| [滤镜 · 内置风格与自定义 LUT](docs/screenshots/filters.jpg) | [HSL · 分色调整](docs/screenshots/hsl.jpg) |
|:---:|:---:|
| [![在森林倒影照片上应用胶片滤镜](docs/screenshots/filters.jpg)](docs/screenshots/filters.jpg) | [![在 HSL 面板单独调整橙色的饱和度](docs/screenshots/hsl.jpg)](docs/screenshots/hsl.jpg) |
| **[裁剪 · 比例与旋转](docs/screenshots/crop.jpg)** | **[画框 · 背景模糊与水印](docs/screenshots/frame.jpg)** |
| [![在冰岛溪流照片上预览 16 比 9 裁剪框](docs/screenshots/crop.jpg)](docs/screenshots/crop.jpg) | [![为日落倒影添加模糊背景画框](docs/screenshots/frame.jpg)](docs/screenshots/frame.jpg) |

- **显影与调色**　使用 LibRaw 处理 RAW，可导入适配相机的 DCP 配置。通过光线、色彩、质感、8 个 HSL 色带和亮度、RGB 通道曲线微调画面。
- **人像与构图**　支持本地人像分析、美肤、塑形、裁剪、旋转与翻转。取景时的画幅遮罩可以写入裁剪配方，完整原片仍保留。
- **照片与配方**　可从相机存储卡选择照片导入，也能链接本机照片。每张照片保存独立配方，常用调整可以存成预设，供其他照片使用。

> 截图均来自 iQOO Neo10。编辑页使用 0.5.89 公开测试版。点击图片可查看大图。[浏览演示样片](docs/samples/) · [摄影作者与许可](#samples)

<a id="cameras" name="cameras"></a>

## 相机兼容性

目前完成 USB PTP 实机验证的是 **Sony α7R IV（ILCE-7RM4）**，使用电脑遥控模式。正式拍摄前请先试拍并确认文件已回传。

| 相机 | 已验证范围 |
|---|---|
| Sony α7R IV | 连接、实时取景、曝光读数、单张拍摄、照片回传 |
| Sony 其他型号、Nikon、Canon、Fujifilm、Panasonic | 已有协议实现，尚未完成实机验证 |

<details>
<summary>查看多帧拍摄与合成的验证进度</summary>

| 功能 | 当前实现 | 验证状态 |
|---|---|---|
| 全景拼接、曝光包围、对焦包围与景深合成 | 可从取景页发起拍摄，回传后自动合成。也可导入已有照片进行离线合成。 | 暂无逐项公开的实机拍摄记录 |
| 手持多帧对齐 | 曝光包围和景深合成在融合前对齐照片，可补偿手持引起的轻微帧间偏移。 | 有带位移样张的对齐测试用例，暂无公开的手持实拍验证记录 |
| 像素位移 | 可离线合成相机已拍好的像素位移原片。 | 有合成样张测试用例，暂无公开实拍验证记录 |
| 双重曝光 | 第一张照片作为第二张的取景参考，第二张回传后自动混合。 | 暂无公开实机拍摄记录 |
| 月亮堆栈 | 连续拍摄月面并保留原片，在编辑页离线对齐和堆栈。 | 有合成样张测试用例，尚未用真实月面照片验证完整流程 |
| 星空堆栈 | 按设定的快门和 ISO 拍摄多张原片，在编辑页离线对齐和堆栈。 | 有合成样张测试用例，尚未用真实星空照片验证完整流程 |

</details>

## 隐私与数据

- **照片**　编辑在本机完成。链接本机照片时保存访问地址，编辑时按需缓存。Android 14 及以上可只授权部分照片。
- **人像**　人脸关键点和人像分割在设备端计算。公开版在构建时将 MediaPipe Tasks 的使用统计记录器替换为空实现，同时移除相关后台调度组件。
- **诊断**　默认构建没有上传地址，报告保存在本机。配置 HTTPS 服务并获得用户同意后，应用才会发送相应报告。报告可能包含设备和相机信息、操作码及选填的联系方式。

<details>
<summary>查看 Android 权限与本机文件位置</summary>

- `INTERNET` 用于用户授权的 HTTPS 诊断上传。默认构建未配置上传地址。
- `ACCESS_NETWORK_STATE` 让诊断上传任务等待网络可用。`RECEIVE_BOOT_COMPLETED` 用于系统重启后保留已调度的诊断任务。配置上传服务且用户授权后，应用才会上传报告。应用通过 Manifest 合并移除 MediaPipe 传递依赖的 datatransport 后台调度组件。
- Release 包中也声明了 AndroidX 用于保护动态注册广播接收器的应用内权限 `com.photobridge.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`。
- 保留本地存储相关权限：`READ_MEDIA_IMAGES`、`READ_MEDIA_VISUAL_USER_SELECTED`、`READ_EXTERNAL_STORAGE`（`maxSdkVersion=32`）、`WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`）。
- USB 主机模式为可选特性（`android.hardware.usb.host`，`required=false`），用于连接相机。
- 本地诊断日志位于应用外部文件目录 `Diagnostics/`（不可用时回退 `filesDir/Diagnostics`）。可在设置中查看待处理报告。

| 数据 | 位置 |
|---|---|
| 原片 | `Pictures/PhotoBridge/Projects/<项目>/原片/`（编辑不改写。删除照片或整个项目前请确认已备份） |
| 成片 | `Pictures/PhotoBridge/Projects/<项目>/成片/` |
| 本机照片链接清单 | `filesDir/links/<sha256(项目名)>.json` |
| 链接照片缓存 | `cacheDir/linked/<sha256(uri)>.<ext>` |
| 每图配方（项目副本） | `<项目>/.photobridge/edits/<原片文件名>.json`（SAF 树授权时） |
| 每图配方（私有降级） | `filesDir/recipes/<sha256(src+size+mtime)>.json` |
| 相机暂存 | `filesDir/camera/`（导入项目后删除） |
| 用户 LUT | `filesDir/luts/<uuid>.cube` 或 `.png` 与 `index.json` |
| 用户 DCP | `filesDir/dcp/<sha256>.dcp` |
| 用户姿势包 | `filesDir/poses/<packId>/` 与 `index.json` |
| 手动预设 | `filesDir/presets/` |
| 本地诊断日志 | 应用外部文件目录 `Diagnostics/`（或 `filesDir/Diagnostics`） |

</details>

<a id="build" name="build"></a>

## 开发者指南

使用 JDK 17 或更高版本、Android SDK 37、NDK `29.0.14206865` 和 CMake `3.22.1`。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后，在仓库根目录运行以下命令。

**Windows PowerShell**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**macOS / Linux**

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

已安装其他签名版本时，Android 会拒绝覆盖安装。卸载前请先备份项目、预设和应用私有数据。

<details>
<summary>Release 签名、架构与版本号</summary>

- 应用 ID：`com.photobridge.app`，启动 Activity：`.prototype.PrototypeActivity`。
- `versionCode` 默认为 `100`，`versionName` 默认为 `1.0.0`。可用 `-PpbVersionCode` / `-PpbVersionName` 覆盖（例如覆盖安装旧版本时需保证 versionCode 不低于已安装版本）。
- **Release 签名**：仓库不提交签名密钥。如需签名 release，可在本地创建未跟踪的 `signing/release.properties`（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`，可选 `storeType`），或通过 `-PpbSigningDir=<绝对路径>` 指向仓库外的签名目录。文件不存在时 release 构建为未签名 APK。本地验证也可加 `-PpbReleaseDebugSigning=true` 使用 debug 签名（仅测试，不可分发给正式用户）。
- **Release arm64 构建**：release 仅打包 `arm64-v8a`，例如：
  ```bash
  sh ./gradlew :app:assembleRelease
  ```

应用使用 Java 11 兼容级别，最低 API 28，编译和目标 API 37。Gradle Wrapper 版本为 9.6.0，仓库使用阿里云镜像并保留 Google Maven 与 Maven Central。

</details>

<details>
<summary>仓库结构与引擎模块</summary>

```
photo-bridge-public/
├─ app/                        Android 应用（Jetpack Compose）
│  └─ src/main/
│     ├─ assets/                     内置滤镜（11 款 LUT、缩略图与 catalog.json）
│     └─ kotlin/com/photobridge/app/
│        ├─ PhotoBridgeApplication.kt  诊断初始化
│        ├─ diagnostics/                本地日志与维护广播
│        └─ prototype/
│           ├─ PrototypeActivity.kt     启动入口（横屏）
│           ├─ domain/                  纯状态机：AppState / Action / Reducer
│           ├─ data/                    素材库、配方、LUT、姿势、相机控制器、画框合成
│           └─ ui/                      Compose 界面与 Store
├─ engine/                     编辑与相机引擎（独立 Gradle 根，通过复合构建接入）
│  └─ modules/pb-*             pb-core-model / render / color / jpeg / raw / analysis / gpu / stitch / export / camera-ptp
├─ docs/                       README 真机截图、演示样片与图标
├─ tools/generate_builtin_filters.py  生成内置 LUT 与缩略图
├─ tools/generate_preview_assets.py   生成预览背景
├─ tools/cloud-logs/            可选诊断服务
├─ THIRD-PARTY-NOTICES.md      第三方组件与许可说明
└─ settings.gradle.kts         includeBuild("engine") + 依赖替换
```

App 通过 `settings.gradle.kts` 的 `includeBuild("engine")` 把 `com.photobridge:pb-*` 替换为 `engine/modules/*`。新增引擎能力时在 `app/build.gradle.kts` 添加对应依赖坐标即可。引擎模块包含相机协议、RAW 显影、GPU 调色、多帧合成和导出等功能，可通过复合构建编译。

</details>

<details>
<summary>可选诊断服务的部署与测试</summary>

Python 3.10 或更新版本。服务以 HTTPS 接收用户授权上传的诊断和反馈 ZIP。请选择 Android 信任的服务证书，存储目录应仅允许服务账号访问。

```sh
python3 tools/cloud-logs/server.py --bind 0.0.0.0 --port 8443 \
  --root /var/lib/photobridge-diagnostics \
  --cert /path/to/fullchain.pem --key /path/to/key.pem
```

构建应用时为 `pbDiagnosticUploadUrl` 设置服务基址，例如 `https://diagnostics.example.com:8443`。默认监听环回地址，`GET /health` 可用于检查服务。

上传使用匿名设备注册、短时单次上传凭证、IP 与设备限流。服务校验摘要和 ZIP 内的 UTF-8 文本条目，不解压归档。报告可能含用户选填的联系方式。ZIP 按 30 天和 1 GiB 的上限清理。

运行本地测试

```sh
python3 -B -m unittest discover -s tools/cloud-logs -v
```

</details>

<details>
<summary>在电脑上验证全景拼接</summary>

PC 端验证工具位于 `engine/modules/pb-engine-stitch/host/panorama/panorama.py`。使用 Python、OpenCV 和 NumPy，运行 `python engine/modules/pb-engine-stitch/host/panorama/panorama.py /path/to/input /path/to/output`，输入目录放入 6 张尺寸一致的 JPG 原片并按文件名排序，每 3 张为一组。程序输出拼接结果和预览。同名输出会覆盖。

</details>

<a id="samples" name="samples"></a>

## 演示样片

以下照片来自 Wikimedia Commons，来源页均标注 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。仓库副本缩放至宽 1920 像素并重新编码为 JPEG。截图中的调色、画框和裁剪示例由 PhotoBridge 在手机上完成。

| 样片 | 原作与摄影作者 |
|---|---|
| [Falls.jpg](docs/samples/Falls.jpg) | [Seljalandsfoss Waterfall, Iceland](https://commons.wikimedia.org/wiki/File:Seljalandsfoss_Waterfall%2C_Iceland_%28Unsplash_TBoYgfj1JlM%29.jpg) · Taylor Leopold |
| [Forest.jpg](docs/samples/Forest.jpg) | [Lake Reflection Landscape](https://commons.wikimedia.org/wiki/File:Lake_Reflection_Landscape.jpg) · Holly's Coastal View |
| [Dusk.jpg](docs/samples/Dusk.jpg) | [Red sunset over blue lake](https://commons.wikimedia.org/wiki/File:Red-sunset-over-blue-lake.jpg) · kordi_vahle |
| [River.jpg](docs/samples/River.jpg) | [Skógafoss waterfall premises 07](https://commons.wikimedia.org/wiki/File:Sk%C3%B3gafoss_waterfall_premises_07.jpg) · Netha Hussain |

[成片示例](docs/samples/Falls-Edited.jpg)由 Falls.jpg 调整亮度曲线后导出。演示样片和截图仅供文档使用，不随 APK 分发。

## 参与贡献

欢迎大家一起完善 PhotoBridge。如果你发现了问题、有功能建议，或测试了新的相机型号，欢迎在仓库提交 Issue。也欢迎通过 Pull Request（PR）提交代码、兼容性修复或文档改进。

反馈相机兼容性问题时，可以附上相机型号、固件版本、手机型号、Android 版本、操作步骤及相关诊断日志。请在分享日志、截图或测试素材前移除个人隐私信息，并确保有权分享相关内容。

## 许可与 Release 对应源码

本项目代码采用 [GNU General Public License v3.0](LICENSE)（仅限版本 3.0）。第三方组件与素材遵循各自的许可，详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

分发 Release APK 时，在同一发布页提供构建该 APK 所用的源码快照，标明对应的 `versionName`、`versionCode` 和源码快照的提交号。源码快照包含应用和引擎源码、Gradle/NDK 构建文件、资源生成脚本以及许可证和声明文件。如果测试构建含有未提交的改动，发布时还应提供这份构建所用的完整源码快照及其校验值。第三方原生库的版本和源码入口列在许可说明中。

## 免责声明

PhotoBridge 是一个开源项目，软件按现状提供。由于相机型号、固件、手机硬件和系统环境存在差异，部分功能仍需实际测试，项目无法保证所有设备上的兼容性、稳定性和处理结果。

使用本软件进行联机拍摄、照片处理或资源管理前，建议备份重要照片和其他数据，并在正式拍摄前验证相关功能。

在适用法律允许的范围内，软件作者及贡献者对软件提供的担保和因使用软件产生的损失，适用 [GPL-3.0 许可证](LICENSE) 第 15、16 条所规定的无担保声明与责任限制。

### 第三方权益反馈

本项目尊重第三方的知识产权和其他合法权益。如果您认为项目中的代码、图片、滤镜、模型或其他资源涉及您的合法权益，请通过仓库 Issue 或仓库维护者公开的联系方式告知我们，并提供相关资源的位置及必要的权利说明。

收到反馈后，我们会尽快核实情况，并根据核实结果及时移除、替换相关内容或补充必要的授权及署名信息。感谢您的提醒与理解。
