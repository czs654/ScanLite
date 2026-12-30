# 轻扫 ScanLite · 许可与致谢声明

本软件整体依据 **GNU General Public License Version 3（GPL-3.0-only）** 授权与分发，全文见仓库根目录 `LICENSE` 与 App 内 `res/raw/gpl_3_0.txt`。

## 修改标注（GPLv3 §5a）

- 2026-12-28：基于 FairScan 分割模型预训练权重，使用 `_model/place_mask.py`、`_model/finetune_fairscan.py` 做了 600 步定向微调，采用 step0400 权重导出为 `assets/fairscan_ft.onnx`；新增 `FairScanEngine.java` 与 `DocDetector.hybridQuad()` 无监督几何 hybrid 判据。
- 2026-12-28：App 内「使用说明与开源许可」增加 GPL-3.0 声明与全文查看入口。
- 2026-12-28（v2.6）：下载 FairScan 真实拍摄数据集 v2.1 用于真实场景标定与第二轮混合微调（`_model/finetune_real.py`），将 step0400 与真实微调 step0100 以 0.4/0.6 权重插值（`ft_real_soup60.pt`），经 `_model/export_onnx_ir9.py` 导出为 `assets/fairscan_ft.onnx`（IR9 / opset 18，与 PyTorch 数值 MAE 3.18e-6）；`DocDetector.hybridQuad()` 判据放宽至 `conv≥0.95 && nv≤4 && IoU<0.90`，`quadApprox()` 增加沿轮廓四边直线拟合细化（`maskLineFitQuad`）。
- 2026-12-28（v2.8）：对 GUI 与导航逻辑做重构（新增 `Ui.java` 交互动效工具类、`HelpUi.java` 统一说明与 GPL 全文入口、暖纸/深墨/赤陶视觉令牌、17 个线性图标、底部常驻三 Tab、单/多页分段控件与页面/编辑返回逻辑修复）；本版未修改 FairScan 权重与检测判据，`assets/fairscan_ft.onnx` 与 v2.7 完全一致（SHA256 `e1a8895d...`）。
- 2026-12-28（v2.7）：增加难例加权 + 边界锐化的迭代微调（`_model/finetune_iter.py`）与 SmartDoc 真实手机帧混合训练探索（`_model/finetune_smartdoc.py`，827 帧与验证帧保持 ±2 帧隔离）；将 `ft_iter1_step0050.pt` 与 `ft_iter3_step0050.pt` 以 0.65/0.35 权重插值成 `ft_soup_13_65.pt`，经 `_model/export_onnx_ir9.py` 导出 IR9/opset18 ONNX 放入 `assets/fairscan_ft.onnx`；`DocDetector.hybridQuad()` 改为条件判据（`conv≥0.95`，`nv≤4` 用 `IoU<0.96`，`nv=5/6` 用 `IoU<0.65`）；新增 `DocDetector.refineQuadToMask()` 以「四边形与掩膜 IoU」为目标做四角坐标下降细化，在长边 640 的降采样掩膜上运算以保证端上实时性。
- 2026-12-29（v2.9）：经典 CV 检测新增「内域同质性」系数（`DocDetector.Ctx.quadHom()`：22×22 双线性采样四边内域 Lab，中位色后统计色度 ±13、亮度 −110~+60 的占比，`score *= (0.45+0.55·homS)`；最小可见面积 0.06→0.04）；`MainActivity` 增加预览轨迹器（角点 EMA + 3 帧确认 + 420ms 保持）；新增文档制存储 `DocStore`（`files/docs/<id>/` + `meta.json`，旧 `files/pages/` 首次启动迁移）与 `DocsActivity` / `DocDetailActivity` / `MineActivity` / `DocAdapter`，底部导航改为「扫描 / 文档 / 我的」，`PagesActivity` 归档至 `ScanLite/_legacy_v28/`；`ExportUtil.shareFile` 改为 `ClipData` + 逐接收包 `grantUriPermission` 分享。本版**未**改动 FairScan 权重（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`）与 `hybridQuad()` 判据。`基准/web29/` 下的 22 张网络测试图仅用于本地离线评估，不随 APK 分发，也不属于本软件产物。
 - 2026-12-29（v3.0）：经典 CV 检测新增白度度量 `DocDetector.Ctx.quadWhite()`（22×22 双线性采样内域，统计 `S<64 且 V>140` 占比）与「白纸优先」选框（`best.white<0.85` 时，白度 ≥0.85 且分数差 ≤0.01 的白纸候选接管）；纸掩膜类轮廓检索由 `RETR_EXTERNAL` 改为 `RETR_LIST`；`hybridQuad()` 增加 `convMin` 重载（静态 0.95、预览 0.90），新增预览兜底 `DocDetector.previewRefine()`（整幅贴边大框时用掩膜复核，0.4s 节流）并在 `MainActivity.analyzeFrame` 接入；新增 `OcrEngine.recognizeTitle()` 与 `DocStore.maybeAutoTitle()` 自动文档标题、`DocStore.TitleListener`、详情页点标题重命名（`Doc.manualTitle` 锁定）。本版**未**改动 FairScan 权重与 ONNX 模型（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`），也未改动 `hybridQuad()` 的既有切换判据（新增的只是 `convMin` 参数与预览兜底入口）。
 - 2026-12-29（v3.1）：`DocDetector` 掩膜细化新增「暗物体修剪」：新增 `objMask()`（长边 720 尺度，`gray < max(40, 0.38×掩膜内 P75)` → 5×5 开运算 → 3×3 膨胀）与 `refineQuadToMask(mask, obj, q, w, h)` 重载，细化评分 `IoU − γ·(框内暗物体/掩膜面积)`（γ=2，仅当初始框内暗物体占比 ∈ [0.3%, 4%] 时启用）。本版**未**改动 FairScan 权重与 ONNX 模型（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`），未改动 v3.0 的 `hybridQuad` 切换判据与白纸优先逻辑。
 - 2026-12-29（v3.1.1）：真机复核发现 Android `Bitmap.createScaledBitmap` 的双线性下采样与本机原型/基准的 `INTER_AREA` 不一致，使 FairScan 掩膜在浅色叠纸场景多吞桌面，故 `DocDetector.detect(Bitmap)` 改为 `Imgproc.resize(..., Imgproc.INTER_AREA)` 统一缩放路径；同时改进 `OcrEngine.recognizeTitle()`（顶部 OCR 区 45%→35%，按行高中位数归一化并以行高/居中度/靠上度综合评分，惩罚过长、过短、高数字占比与公司后缀行），修正表格说明行被误选为文档标题的问题。本版**未**改动 FairScan 权重与 ONNX 模型（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`），也未改动 v3.1 暗物体修剪与 v3.0 的 hybrid 判据、白纸优先逻辑。
 - 2026-12-29（v3.1.2）：`DocDetector.previewRefine()` 取消「CV 框面积 ≥55% 且 ≥2 角贴边」的硬门槛，改为按 0.4s 节流对每帧做 FairScan 掩膜复核；`hybridQuad()` 新增 7 参重载，在保留原「整幅贴边大框」判据之外，增加仅用于预览的翻页连拍门控（`conv≥0.95 && nv≤4 && iou<0.90 && 0.35≤掩膜/CV框面积比≤0.90 && CV框对掩膜包含率≥0.85`），解决翻页时纯 CV 把「翻起的空白页 + 下方平铺页」并成一个大梯形的问题；静态路径参数保持 `bigFrame=true, allowFlip=false`，行为与 v3.1.1 完全一致。本版**未**改动 FairScan 权重与 ONNX 模型（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`）。
 - 2026-12-29（v3.1.3）：新增 `OrientationRectifier.java`，在 `Filters.warp()` 导出透视裁切前按页内文字行 / 表格线的霍夫方向修正四角（旋转 `-angle`、带一致性/角度门控与回退保护），使导出页文字水平、竖排竖直；`DocDetector` 检测逻辑与 FairScan 权重（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`）均未改动。
 - 2026-12-29（v3.2）：① 新增 `PageViewActivity` 单页大图查看与「旋转 90°」，在 `ResultActivity`、`DocDetailActivity` 增加点击查看入口与结果页「旋转」按钮，`ImageUtil.rotateSavedPage90()` 原地写回旋转后的页图，使 PDF/JPG/OCR/分享按旋转方向导出；② 改进默认「智能」滤镜（`Filters.scannerEnhance()`：背景高斯 sigma=min/10、2% 分位自适应黑场、保色相缩放与红章保色、轻 CLAHE + USM），解决浅色字迹发灰问题；其余 17 种滤镜、`DocDetector` 检测逻辑与 FairScan 权重（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`）均未改动。
 - 2026-12-29（v3.3）：① 新增 `PageOrientation.java`，落盘前用随包离线 ML Kit 中文 OCR 在 0°/90°/270° 按宽横行得分自动摆正一次（0° 偏置 + 最低分 + 领先阈值保护竖排正立与低置信页），单页 `EditActivity` 与连拍 `MainActivity` 两处保存链路接入，手动旋转保留不变；② 统一四页底部 Tab 栏几何（52dp 行高 + 6/4dp 边距），移除窗口切换动画的 alpha 透明渐变并补 `windowBackground`，新增 `Ui.tabPress()` 平稳按压替代过冲回弹，修复三主页面切换时边框跳动与边缘闪烁。`DocDetector`、FairScan 权重（`assets/fairscan_ft.onnx` 仍为 SHA256 `e1a8895d…`）与滤镜均未改动。

## 上游致谢

- **FairScan**（`https://github.com/pynicolas/FairScan`、`https://github.com/pynicolas/fairscan-segmentation-model`），作者 Pierre-Yves Nicolas，GPL-3.0-only。本软件使用了其预训练分割模型权重并做微调，保留了其许可证与版权声明。
- **SmartDoc 2015**（`https://github.com/microsoft/SmartDoc`、`https://huggingface.co/datasets/microsoft/smartdoc`），Microsoft Research，CC BY 4.0。本软件在 v2.7 开发过程中使用其真实手机拍摄帧作为独立验证集（300 帧）与辅助训练集（827 帧，与验证帧 ±2 帧隔离），在此署名致谢。
- 本软件**未**从夸克浏览器提取或复用任何代码、资源或模型权重。

## 第三方依赖及其许可

| 依赖 | 许可 | 用途 |
|---|---|---|
| OpenCV Android 4.12.0 | Apache-2.0 | 图像处理与经典 CV 检测 |
| ONNX Runtime Android 1.19.2 | MIT | FairScan ONNX 端上推理 |
| AndroidX / CameraX / Material | Apache-2.0 | 相机与界面 |
| ML Kit Text Recognition Chinese 16.0.1 | Apache-2.0（SDK 另受 Google 服务条款约束） | 离线中文 OCR |

## 对应源码（Corresponding Source）

本仓库包含重建 APK 所需的全部源码：`app/` 工程、Gradle 构建配置、`app/src/main/assets/fairscan_ft.onnx` 微调权重与 `docs/` 版本说明，构建步骤见 `README.md`。源码免费提供，不设密码、无需审批。模型训练/评估脚本与第三方数据集不属于重建 APK 的必要源码，未随本公开仓库分发；如需复现微调过程可联系维护者。

## 分发须遵守

1. 任何对外分发（含收费售卖）都须随附 GPL-3.0 全文，并保留版权、无担保与修改声明；
2. 在每个提供 APK 下载的渠道同地/同等方式免费提供对应源码访问（GPLv3 §6d），或提供至少 3 年有效的书面源码要约（§6b）；
3. 不得通过 EULA、NDA 或防篡改机制剥夺接收者复制、修改、再分发与再售卖的 GPL 权利（§7、§6 Installation Information）；
4. 不得混入 GPL-3.0 不兼容的依赖或 SDK。
