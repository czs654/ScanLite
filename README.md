# 轻扫 ScanLite

> 把纸面收进手机，干净、安静、**不上传**。
>
> 一款独立、离线、自用的安卓扫描 App：自动找边、透视矫正、单页/多页连拍、18 种滤镜、离线中文 OCR 标题与文字提取、文档管理与 PDF 分享。**零网络权限**，全部在本机完成。

当前版本：**v3.3**（`versionCode 19` / `versionName 3.3`），许可证：**GPL-3.0-only**。

## 功能

- **文档框识别**：经典 CV + 白纸优先策略 + FairScan 微调分割模型（端上 ONNX 推理）+ 无监督几何 hybrid 判据；支持浅色桌面白纸、纸被截断、叠纸暗物体修剪、翻页连拍预览门控。
- **透视矫正与方向**：导出前按页内文字行/表格线霍夫方向微调四角（v3.1.3）；保存前用离线 ML Kit 中文 OCR 在 0°/90°/270° 打分自动摆正一次，竖排正立与低置信页不误转（v3.3）；手动 90° 旋转仍可用于个别修正。
- **单页查看与旋转**：结果页/文档详情页点击缩略图查看大图，可旋转 90°；旋转原地写回页图，导出 PDF/JPG、OCR 与分享方向自动一致（v3.2）。
- **默认「智能」扫描仪式增强**：大尺度背景估计 + 2% 分位自适应黑场 + 保色相缩放与红章保色 + 轻 CLAHE/USM，改善浅色字迹发灰（v3.2）。另有 18 种滤镜可选。
- **文档制管理**：多页归一个文档，自动 OCR 标题、点标题重命名、PDF 导出与分享。
- **三主页面**：扫描 / 文档 / 我的，统一底栏几何与平稳切换动画（v3.3）。
- **隐私**：`AndroidManifest.xml` 仅申请相机权限，显式移除了 ML Kit / CameraX 合并进来的 `INTERNET` 与 `ACCESS_NETWORK_STATE`。

## 界面展示

### 三主页面（真实界面演示）

![轻扫 ScanLite 三主页面](docs/screenshots/01_overview_v33.png)

### 扫描流程与默认增强（真实界面演示）

![扫描流程与默认增强](docs/screenshots/02_workflow_v33.png)

单张页面见 [`docs/screenshots/`](docs/screenshots/)：`real_home.jpg`、`real_docs.jpg`、`real_mine.jpg`、`real_crop.jpg`、`real_filter.jpg`、`real_result.jpg`、`enhance_before_after_v32.jpg`。

> 说明：以上为**真机 App 的真实界面演示**（布局、按钮、裁切框、滤镜条均为实际运行画面），仅将界面中出现的实拍文档照片、标题与状态栏时间替换为**合成示例图片**，因此不含真实文档或业务数据。

## 下载

- 编译好的 **arm64-v8a** 安装包见本仓库 [Releases](../../releases)（v3.3 对应 `ScanLite-v3.3-arm64.apk`，使用 debug 签名，覆盖安装需与旧版同签名）。
- 也可以按下面的步骤自行从源码编译，或使用 GitHub Actions 自动构建。

## 从源码构建

要求：JDK 17+、Android SDK（compileSdk 36，Android Gradle Plugin 8.13.2）。

```bash
# 1. 配置本机 SDK 路径（不要提交 local.properties，已加入 .gitignore）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. 编译 release APK（与 Release 资产同源）
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

在项目根目录执行；Windows 使用 `gradlew.bat`。也可直接运行 `./gradlew lintRelease` 做静态检查。

首次构建会联网从 `google()` / `mavenCentral()` 拉取 AndroidX、CameraX、OpenCV、ONNX Runtime、ML Kit 等依赖；**App 运行时不需要网络**。

## 自动构建（CI）

`.github/workflows/android-release.yml`：

- 推送到 `main` 或发起 PR 时自动编译 release APK 并上传为 Actions artifact；
- 打 `v*` 标签时自动编译并创建 GitHub Release，附上 `ScanLite-<versionName>-arm64.apk`。

## 目录结构

```text
.
├── app/src/main/java/com/czs/scanlite/   # 全部 Java 源码（检测、滤镜、OCR、导出、UI）
├── app/src/main/assets/fairscan_ft.onnx  # 微调后的 FairScan 分割模型（约 17 MB，随包离线推理）
├── app/src/main/res/                     # 布局、图标与 GPL-3.0 全文 (res/raw/gpl_3_0.txt)
├── docs/                                 # 版本验收与算法说明
├── LICENSE                               # GPL-3.0 全文
├── NOTICE.md                             # 修改标注（GPLv3 §5a）与第三方许可致谢
└── .github/workflows/                    # 自动编译与 Release 工作流
```

## 许可与致谢

整体以 **GPL-3.0-only** 授权，详见 `LICENSE` 与 `NOTICE.md`。

- 分割模型基于 [FairScan](https://github.com/pynicolas/FairScan)（Pierre-Yves Nicolas，GPL-3.0-only）的预训练权重定向微调而来。
- 开发评估使用 [SmartDoc 2015](https://github.com/microsoft/SmartDoc)（Microsoft Research，CC BY 4.0）真实手机帧作为独立验证集与辅助训练集。
- 运行依赖：OpenCV Android（Apache-2.0）、ONNX Runtime Android（MIT）、AndroidX / CameraX / Material（Apache-2.0）、ML Kit Text Recognition Chinese（Apache-2.0，另受 Google 服务条款约束）。
- 本软件为独立实现，未从任何第三方商业扫描 App 提取或复用代码、资源或模型权重。

分发须遵守 GPLv3：随附许可证全文、保留修改标注与版权声明，并在提供 APK 的同等位置免费提供对应源码。
