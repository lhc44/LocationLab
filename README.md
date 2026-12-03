# LocationLab · 定位实验室

[English](README.en.md) · [GitHub Releases](https://github.com/lhc44/LocationLab/releases) · [更新日志](CHANGELOG.md)

LocationLab 是一个免 Root 的 Android 定位测试工具。它通过 Android 开发者选项里的「模拟位置信息应用」，让开发者在自己的设备上复测固定位置、随机区域和移动路线。这个仓库是原生 Java 的免 Root 版，不是 LocationLab X，也不需要 LSPosed、独立服务端或账号。源代码采用 [Apache-2.0](LICENSE)；百度地图 SDK 和地图服务遵循百度的相应条款。

## 下载和第一次使用

1. 从 [Releases](https://github.com/lhc44/LocationLab/releases) 下载 ARM64 安装包压缩档，用支持 AES ZIP 的工具（例如 7-Zip）解压，再安装其中的 APK。解压密码由维护者单独提供。
2. 打开手机的「开发者选项 → 选择模拟位置信息应用」，选中 LocationLab。开启系统定位，并按提示给应用定位权限。保留通知权限，方便在通知栏停止模拟。
3. 首次使用时可按提示启用百度地图，搜索地点或点地图选点；也可以直接输入经纬度。GitHub 安装包沿用已有发行配置；从仓库自行构建时，源码不附带发行用 AK，需要按下文自行申请。
4. 测试后点「停止」，或通过前台通知停止。不要同时运行多个模拟定位应用。

项目要求 Android 8.0（API 26）及以上；GitHub 安装包面向 ARM64。此发行 APK 的应用 ID 是 `com.locationlab.app.recovery`。若设备上的旧版本包名和签名与它相同，可以覆盖更新；如安装的是其他签名或其他包名的自编版，请勿假定能覆盖或迁移数据。

## 能测试什么？

| 功能 | 怎么用 |
| --- | --- |
| 固定点 | 选坐标并启动；每次上报同一个点，可用于权限、距离和地理围栏测试。 |
| 圆形／多边形随机 | 设圆心和半径，或在地图加顶点。每次启动只生成一个坐标；暂停、锁屏和切后台都不重抽。停止后再启动才开启新一轮；也可设随机种子来复现。 |
| 路线 | 地图编号点可拖动、插入、排序或反转。支持单次、循环、往返，支持全局与分段速度、到点停留、暂停继续及进度显示。路线用本地插值，不调用在线道路规划。 |
| 参数 | 可调精度、海拔、刷新间隔（250–5000 毫秒）、持续时长和结束行为。低精度、位置跳变、暂停上报等是独立测试选项。 |
| 收藏和历史 | 收藏保存完整方案，加载后不会自动启动。历史记录实际启动过的任务和随机点，数据保存在设备上。 |
| 百度地图（自行配置） | 支持地图选点、准星精确选点、底图切换，以及停止输入约 450 毫秒后显示的地址搜索结果；经纬度输入走本地解析。 |

v1.1.4 把同一帧模拟位置发给 GPS，以及设备支持的网络定位、系统融合定位来源；某个来源失效时会尝试恢复，停止后清理本次注册的测试来源。**Android 仍会标记模拟位置**。第三方应用可能使用各自的缓存、网络推断或定位 SDK，不能保证所有 App 都消除回跳。

## 自己开发：包名、百度 AK、签名分别怎么配？

### 1. 准备环境并改包名

需要 **JDK 17、Android SDK Platform 35、Build Tools 35.0.0**。项目自带 **Gradle 8.11.1 Wrapper**，使用 **Android Gradle Plugin 8.9.2**；百度地图与地点检索依赖采用 **Baidu Android SDK 9.0.0**。

```bash
git clone https://github.com/lhc44/LocationLab.git
cd LocationLab
./gradlew :app:signingReport
```

Windows 使用 `gradlew.bat`。在 `app/build.gradle` 的 `defaultConfig` 里，把 `applicationId` 换成你自己的唯一标识，比如 `com.example.locationtest`。不需要为此修改 Java 的 `namespace` 或包目录。申请 AK 时使用**实际 APK 的包名**：默认是你设置的 `applicationId`；加 `-PrecoveryInstall` 会附加 `.recovery`。开发自己的版本通常不需要此参数。

### 2. 在百度地图开放平台申请 Android AK

1. 在[百度地图开放平台](https://lbs.baidu.com/)创建 **Android SDK** 类型的应用，按官方流程设置地图和检索服务。不要用浏览器端或服务端 AK 替代。
2. 填入实际 APK 包名和签名证书的 **SHA-1**。调试版取 `signingReport` 的 debug 证书 SHA-1；发布版取你自己用于签 APK 的证书 SHA-1。
3. 在构建时注入 `LOCATIONLAB_BAIDU_AK`。项目会将它写入 Android Manifest 的百度 SDK 配置。不需要修改 `AndroidManifest.xml`，也不要把 AK、签名密码或 keystore 写进仓库。

Linux / macOS：

```bash
read -rsp "Baidu Android AK: " LOCATIONLAB_BAIDU_AK; echo
export LOCATIONLAB_BAIDU_AK
./gradlew :app:assembleDebug
unset LOCATIONLAB_BAIDU_AK
```

Windows PowerShell：

```powershell
$env:LOCATIONLAB_BAIDU_AK = Read-Host "Baidu Android AK"
.\gradlew.bat :app:assembleDebug
Remove-Item Env:LOCATIONLAB_BAIDU_AK
```

调试 APK 位于 `app/build/outputs/apk/debug/`。不设置 AK 也能构建，但百度底图和在线地点检索不会启用。如遇百度状态码 230，先核对 Android 应用类型、最终包名、签名证书 SHA-1 和应用所用的 AK，再用一个常见地点测试。不建议反复重试掩盖鉴权问题。参见[百度 AK 配置文档](https://lbs.baidu.com/docs/guide?title=android-guide%2Fcreate-project%2Fak)和[错误码对照表](https://lbsyun.baidu.com/docs/android?title=androidsdk%2Fguide%2Faddition-func%2Ferrorcode)。

### 3. 用自己的证书签发布包

`./gradlew :app:assembleRelease -PphoneAbi=arm64-v8a` 生成 Release 构建。通过 Android Studio 的 **Generate Signed Bundle / APK**，或用 Android SDK 的 `zipalign` 和 `apksigner` 做对齐、签名与验签。需要上架或长期分发时，保存好同一把发布签名，后续更新必须延续证书。参见 [Android 应用签名指南](https://developer.android.com/studio/publish/app-signing)。

百度 Android AK 是 APK 里的客户端凭据，**即使没有提交到 Git，也可以从安装包读出**。公开分发自己的带地图版本时，请使用独立的客户端 AK，绑定准确的包名与签名，管理配额，并且不要将服务端密钥放进 APK。

## 项目结构

| 路径 | 职责 |
| --- | --- |
| `MainActivity.java` / `LabUi.java` | 主界面、搜索输入、参数、收藏和历史 |
| `LabMap.java` / `BaiduPlaceSearch.java` | 百度底图、选点和地点检索 |
| `Geo.java` / `CoordinateInput.java` / `RandomArea.java` | 坐标换算、输入解析和区域抽样 |
| `SimulationService.java` / `SystemLocationMonitor.java` | 模拟前台服务、定位源注册/恢复、系统位置观测 |
| `Scenario.java` / `PlaybackTimeline.java` | 模拟方案及路线时序计算 |
| `tools/` / `.github/workflows/android.yml` | 场景校验、持续集成构建 |
| `docs/` | [场景格式](docs/SCENARIO.md)、[数据与网络](docs/PRIVACY.md)、[验证记录](docs/VALIDATION.md) |

内部使用 WGS 84 存储和上报坐标；输入和地图之间按需换算 WGS 84、GCJ-02、BD-09。启用百度地图后，底图和地址搜索会联网；收藏、历史及模拟计算在本机处理。使用自己有权测试的设备及应用，提交 Issue 时请勿上传真实住址、AK 或私钥。

## 问题反馈

如果出现定位回跳或停止后未恢复，请附上 Android 版本、机型、LocationLab 版本、模拟模式、刷新间隔和复现步骤，区分「地图镜头移动」和「定位点真的变了」。不需要公开实际测试坐标。
