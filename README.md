# PhotoSweep · 相册清扫

PhotoSweep is a fully on-device Android photo-cleanup assistant: every photo runs through the SigLIP vision tower, gets scored against text prototypes, and is grouped into three confidence tiers for manual review before anything is moved to the system trash. No INTERNET permission, no file moves/renames, no pre-filtering or sampling.

纯手机运行的相册清理候选 App：**每张照片全量跑 SigLIP 图像塔 → 向量入库 → 文本原型打分 → 三档置信**，预览后经系统回收站删除。不联网（不申请 INTERNET 权限）、不移动/改名原文件、无预筛无抽样。

## 功能

- **全量单级流水线**：缩略图 → SigLIP-base-patch16-224（int8，91.4MB，构建前生成见下）→ 768 维 fp16 向量（Room 存储）→ 逐提示词原型取最大值与 `keep` 基底类做差得分 → 阈值分档。
- **三档候选**：确定性（tier1：边际 ≥0.085，或重复组成员）/ 高置信（≥0.055）/ 中置信（≥0.035，默认不预选）。
- **近重复聚类**：随机超平面 LSH（4 表 × 10 bit）+ 并查集，余弦 ≥0.93 归组，保留拍摄时间最早的一张。
- **保守删除**：默认只勾选 tier1+tier2；删除走 `MediaStore.createTrashRequest`（系统确认 + 回收站 30 天可恢复）；删除前导出清单 JSON 到 `filesDir/manifests/`。
- **端侧反馈学习（v1.0.5）**：在「待删预览」点缩略图右上角 ★ 或到「反馈学习」页做主动复查，标记「保留 / 可删」；App 用已缓存的 768 维向量做 kNN 记忆库调整——保留样本保护相似照片（margin 降权），可删样本加权相似照片；主动学习优先挑选 margin 最接近判定边界、最拿不准的照片请用户确认。反馈只存本机 Room，不上传，可逐条撤销或清空；改动后几秒内重排全库，无需重新推理，升级保留原索引（DB v1→v3 自动迁移，被“保留”的重复组成员不再被强制列为候选）。
- **后台与续跑**：前台服务常驻进度通知，可暂停/继续/停止；进度落 Room，按 `_ID` 断点续跑（停止、杀进程后重开可“继续处理（剩余 N 张）”，上次失败项会重试）；电池 ≥43℃ 降速、≥46℃ 暂停 30s。

## 目录

```
app/src/main/java/com/photosweep/app/
  core/      Half(fp16) · PrototypeModel(打分) · DupCluster(LSH 聚类) · TasteModel(反馈偏好调整) · ActiveLearning(挑边界样本)   ← 纯 JVM，可单测
  data/      Room：PhotoEntity / PhotoDao / FeedbackEntity / FeedbackDao / AppDatabase
  ml/        ThumbLoader（loadThumbnail + 白底铺平）· SiglipEmbedder（ONNX Runtime）
  pipeline/  PipelineState · ScanPipeline（MediaStore 同步 + 全量推理 + 聚类）· TasteRescorer（偏好重算）
  service/   EmbedService（前台服务 + 通知）
  ui/        Compose：HomeScreen / PreviewScreen / LearningScreen / AppViewModel
app/src/main/assets/
  prototypes.json                       逐提示词原型向量 + 阈值 + 中文类别名
  models/siglip_vision_int8.onnx        SigLIP 视觉塔（int8，不入库，按下方步骤生成）
tools/prototype/                        PC 端模型改写/标定/导出脚本（Python，仅构建期使用）
```

## 构建

- JDK 17、Android SDK Platform 35、Build-Tools 35.0.0、Gradle 8.9；仅 arm64-v8a。
- 先生成模型资产（见下节），再执行 `gradle assembleDebug`（或 `./gradlew`），产物：`app/build/outputs/apk/debug/app-debug.apk`。
- 单元测试：`gradle testDebugUnitTest`（用 `tools/prototype` 导出的真实图片向量核对 Kotlin 打分与聚类结果）。

## 模型与资源复现

模型权重不入库（91MB 二进制），从 HuggingFace `Xenova/siglip-base-patch16-224` 获取后本地改写即可：

```bash
mkdir -p tools/prototype/model_dl
cd tools/prototype/model_dl
base=https://hf-mirror.com/Xenova/siglip-base-patch16-224/resolve/main/onnx
curl -L -o onnx_vision_model_int8.onnx  $base/vision_model_int8.onnx
curl -L -o onnx_text_model_int8.onnx    $base/text_model_int8.onnx
curl -L -o tokenizer.json               https://hf-mirror.com/Xenova/siglip-base-patch16-224/resolve/main/tokenizer.json
curl -L -o preprocessor_config.json     https://hf-mirror.com/Xenova/siglip-base-patch16-224/resolve/main/preprocessor_config.json
cd ../..
python dequant_conv.py model_dl/onnx_vision_model_int8.onnx model_dl/onnx_vision_model_int8_convfp32.onnx
cp model_dl/onnx_vision_model_int8_convfp32.onnx ../../app/src/main/assets/models/siglip_vision_int8.onnx
python export_assets.py   # 重新导出 prototypes.json 与 test_vectors.json（依赖 onnxruntime、numpy、pillow、tokenizers==0.21.4）
```

视觉塔与文本塔只用于离线导出原型向量；APK 内只打包 `prototypes.json` 与改写后的视觉塔。

## 重新标定阈值 / 换提示词

`tools/prototype/trial_siglip.py` 定义类别与提示词；`tune_prompts.py` 用 `eval_imgs/`（不入库）对比候选提示词；`export_assets.py` 重新生成 `app/src/main/assets/prototypes.json` 与 `app/src/test/resources/test_vectors.json`。v3 提示词的改动：keep 覆盖插画/动漫壁纸/系统壁纸，blank 收紧为全黑全白，各类补齐真实场景说法。

## 已知边界

- 仅 arm64 真机运行，推理固定用 ONNX Runtime 默认 CPU EP（MLAS）。onnxruntime-android 1.20 不支持模型里的 `ConvInteger(10)`（XNNPACK 与 CPU EP 均报 ORT_NOT_IMPLEMENTED），因此 `dequant_conv.py` 把该节点改写为 `DequantizeLinear + fp32 Conv`，其余 77 个 `MatMulInteger` 保留；启动时会先做一次自检推理。QNN/NPU 路径尚未接入（需 Qualcomm AI Hub 预编译模型）。
- 零样本语义打分对“模糊/带人脸的重度过曝”不敏感：这类照片多数落在中置信或干脆不标记，偏向保守不漏删。
- 模型来源：`siglip-base-patch16-224`（Google SigLIP，Apache-2.0），ONNX int8 量化导出来自 `Xenova/siglip-base-patch16-224`。

## License

MIT © 2026 LaPiGe
