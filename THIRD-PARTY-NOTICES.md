# Third-Party Notices

下文列出主要第三方组件、模型及许可文件。本次打包核对以 `0.5.83-public-test` 的 arm64-v8a Release 测试包为准。其他架构和构建变体需要单独核对。

## LibRaw（`pb-engine-raw`）

- 组件：`com.github.dburckh:AndroidLibRaw:2.0.7` AAR 提供的 `libraw.so`，由 JNI 库 `libphotobridge_raw.so` 动态链接。`2.0.7` 是 AAR 版本。Release APK 中 `lib/arm64-v8a/libraw.so` 的版本字符串为 `0.21.4-Release`，仓库头文件也标明 LibRaw `0.21.4`。
- [LibRaw 官方许可](https://www.libraw.org/about)允许应用选择 LGPL-2.1 或 CDDL-1.0。本项目对 LibRaw 采用 LGPL-2.1，保留上游双许可文件。仓库 `engine/modules/pb-engine-raw/src/main/assets/licenses/libraw/` 与 APK `assets/licenses/libraw/` 中均包含 `COPYRIGHT`、`LICENSE.LGPL`、`LICENSE.CDDL` 和 `NOTICE.txt`。
- 仓库中两份预编译库均与 [AndroidLibRaw 2.0.7 AAR](https://jitpack.io/com/github/dburckh/AndroidLibRaw/2.0.7/AndroidLibRaw-2.0.7.aar) 的对应文件逐字节一致。核对所用 SHA-256 如下。

| ABI | libraw.so 的 SHA-256 |
| --- | --- |
| arm64-v8a | `e69f7fbae130169ece343b0b0207417bd60f6bb35970d487458f58f1d69a9a4b` |
| x86_64 | `24c8add9160b950ee03ba10d835f7404ee8fd617b9cfda8a42aaa3fd5e598589` |

[AndroidLibRaw 2.0.7](https://github.com/dburckh/AndroidLibRaw/tree/5e6471b96c0fb0528970c1f1412313d470f11491) 的构建脚本固定了 [LibRaw 0.21.4](https://github.com/LibRaw/LibRaw/tree/9646d776c7c61976080a8f2be67928df0750493e) 和 [LibRaw-cmake](https://github.com/LibRaw/LibRaw-cmake/tree/35127051d127f1e1e3dc0ec3a9f59fa48a244ddd) 两个子模块。仓库随两份预编译库提供 [LibRaw 0.21.4 对应源码包](third_party/LibRaw-0.21.4-source.zip)，包含上述两个子模块的源码、上游 CMake 构建脚本、许可文件和 `SOURCE-INFO.txt`。解压后可按其中的说明使用 Android NDK 直接构建 `raw` 目标。此方式不需要 AndroidLibRaw 示例应用、JNI 封装和备用 OpenMP 库。单独分发预编译库时，请在同一下载位置提供对应源码。也可按以下步骤从上游取得源码并构建。

```sh
git clone --branch 2.0.7 --recurse-submodules https://github.com/dburckh/AndroidLibRaw.git
cd AndroidLibRaw
./gradlew :libraw:assembleRelease
```

Windows 可用 `gradlew.bat :libraw:assembleRelease`。从生成的 AAR 提取 `jni/<ABI>/libraw.so`，替换本仓库 `engine/modules/pb-engine-raw/src/main/cpp/libraw/<ABI>/libraw.so` 后重新构建应用。JNI 桥接库与 LibRaw 分开链接，可按此方式替换 ABI 兼容的修改版。

## OpenCV（`pb-engine-stitch`）

- 组件：OpenCV 4.12.0 Android SDK（静态链接 `stitching`、`features2d`、`calib3d`、`imgproc`、`core` 到 `libpbstitch.so`）。
- 许可：Apache License 2.0。随包提供 OpenCV Android SDK 附带的第三方许可文本。本次 arm64-v8a Release 的拼接模块链接清单中未列入 IPP。x86_64 构建的链接清单包含 `libippicv.a` 和 `libippiw.a`，分发该架构成品前请单独核对实际链接内容和附带许可。
- 许可文本位置：
  - `engine/modules/pb-engine-stitch/src/main/assets/licenses/opencv/LICENSE`
  - `engine/modules/pb-engine-stitch/src/main/assets/licenses/opencv/3rdparty/`（保留许可和署名，libjpeg-turbo 许可见 `libjpeg-turbo-LICENSE.txt`）
- OpenJPEG 由 Université catholique de Louvain 的 Image and Signal Processing Group 维护，获 CNES、CS 和 intoPIX 支持。JPWL 模块由 University of Perugia 的 Digital Signal Processing Lab 开发。许可见 `libopenjp2-LICENSE`。
- libjpeg-turbo 源于 Miyasaka Masaru 开发的 libjpeg/SIMD，TigerVNC 和 VirtualGL 项目曾参与改进。
- Release APK 在 `assets/licenses/opencv/` 下包含上述许可文件。对应版本见 [OpenCV 4.12.0 发布页](https://github.com/opencv/opencv/releases/tag/4.12.0)。

- 本项目对 OpenCV 依赖的 ittnotify 选择 [BSD 许可](https://github.com/opencv/opencv/blob/4.12.0/3rdparty/ittnotify/src/ittnotify/ittnotify_static.c)，保留上游附带的两份许可文本。

## MediaPipe Tasks Vision 与模型（`pb-engine-analysis`）

- 组件：`com.google.mediapipe:tasks-vision:1.1.1`、`tasks-core:1.1.1`（Apache-2.0）。`pb-engine-gpu` 中的 GLSL 着色器为本项目编写，不属于 MediaPipe 资产。
- 模型：`selfie_multiclass_256x256.tflite`（Selfie Multiclass Image Segmenter float32）、`face_landmarker.task`（Face Landmarker float16），均为 Apache-2.0，来源与 SHA-256 记录见 `PROVENANCE.txt` / `FACE-PROVENANCE.txt`。
- 许可与 NOTICE 位置：`engine/modules/pb-engine-analysis/src/main/assets/portrait-analysis/`。Release APK 的 `assets/portrait-analysis/` 含 `LICENSE-Apache-2.0.txt`、`NOTICE-MediaPipe-1.1.1.txt` 及两份模型来源记录。已核对包内两个模型的 SHA-256 与各自记录一致。
- MediaPipe 分析在设备上运行。应用构建时将 TasksStatsLoggerFactory 中创建统计记录器的调用改为使用 MediaPipe 自带的 TasksStatsDummyLogger，禁用该路径的使用与性能统计。保留上游 NOTICE。Manifest 屏蔽 datatransport 后台调度组件。应用自己的诊断上传配置见 README。

## jpge.cpp（`engine/modules/common/jpeg`）

- 组件：Richard Geldreich 的 `jpge` JPEG 编码器（`jpge.cpp` / `jpge.h`）。
- 许可：Public Domain 或 Apache License 2.0 双许可（源码文件头保留完整声明）。
- 位置：`engine/modules/common/jpeg/jpge.cpp`、`jpge.h`。

## AndroidX / Jetpack Compose / Kotlin / 其他 Gradle 依赖

- 组件（直接依赖）：
  - `androidx.activity:activity-compose:1.13.0`
  - `androidx.compose.ui:ui:1.12.0`、`ui-graphics:1.12.0`、`foundation:1.12.0`
  - `androidx.compose.material3:material3:1.5.0`
  - `androidx.exifinterface:exifinterface:1.4.1`
  - Kotlin 标准库与 Jetpack Compose 编译器插件（`org.jetbrains.kotlin.plugin.compose:2.2.20`）
- 许可：Apache License 2.0（及各自传递依赖的相应开源许可，如 Kotlin 的 Apache-2.0）。
- 打包核对：Release APK 的 `META-INF/` 下查到 5 项依赖许可，分别是 `androidx.annotation:annotation`、`androidx.collection:collection`、`androidx.collection:collection-ktx`、`androidx.lifecycle:lifecycle-common` 和 `androidx.lifecycle:lifecycle-common-java8` 的 `LICENSE.txt`。
- 这 5 项只反映 APK 中实际找到的 `META-INF/` 许可条目。发布时应对照 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 核对完整依赖清单，并随发布材料提供需要保留的许可证与 NOTICE。

## 应用内素材

- 现有预览背景由 `tools/generate_preview_assets.py` 生成
- 自定义 GLSL shader 位于 `engine/modules/pb-engine-gpu/src/main/assets/shaders/`，由本项目编写，用于引擎内部渲染。
- 内置 LUT 与缩略图由本项目的 `tools/generate_builtin_filters.py` 生成。脚本以代码中的色彩公式和程序绘制的预览场景为素材来源。姿势包、附加 LUT 和 DCP 相机配置由用户导入，水印使用系统字体。

## 相机协议资料（`pb-camera-ptp`）

- [libgphoto2 PTP2](https://github.com/gphoto/libgphoto2/tree/master/camlibs/ptp2) 的厂商操作码、Canon EOS 事件字段和 Nikon 取景状态位定义。上游许可见 [COPYING](https://github.com/gphoto/libgphoto2/blob/master/COPYING) 和相关文件头。
- [SharpAstro FC.SDK](https://github.com/SharpAstro/FC.SDK) 的 Canon 取景输出和 EOS 事件参考，许可见上游仓库。
- `PtpDiagnostics` 向宿主输出可读操作码、响应码、字节数和连接信息。取景与照片载荷不写入诊断报告。
- 厂商名称用于说明设备兼容性。

## RAW 测试样本

- 文件：engine/modules/pb-engine-gpu/src/androidTest/assets/raw/canon-a410-cc0.dng
- 来源：[raw.pixls.us Canon PowerShot A410 CHDK DNG](https://raw.pixls.us/data/Canon/Canon%20PowerShot%20A410/CANON_A410_CHDK_CRW_0741.DNG)，许可为 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)（原有来源记录）。
- SHA-256：f0d2fe47507fadf50008bddbc6bd2c5e39fddbe90cca6bca72dd360fa0e0eb38。
- 用途：NativeRawDeviceTest 的 RAW 显影及半尺寸验证，属于 Android 测试资产。
