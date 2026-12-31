"""
导出安卓端资源：
  app/src/main/assets/prototypes.json     —— 逐提示词原型向量 + 阈值 + 中文类别名
  app/src/test/resources/test_vectors.json —— 测试图片的 fp16 向量与期望类别（供 JVM 单元测试核对 Kotlin 打分/聚类）
用法: python export_assets.py
"""
import base64, json, os, sys
import numpy as np
from PIL import Image, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import trial_siglip as T  # noqa: E402

ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
TESTRES = os.path.join(ROOT, "app", "src", "test", "resources")
os.makedirs(ASSETS, exist_ok=True)
os.makedirs(TESTRES, exist_ok=True)

# v3 提示词在 eval_imgs(18 张真实感样例) 上的 margin：正常照片/插画壁纸 ≤ +0.018；弱可删(模糊/二维码截图 +0.039/+0.053)；
# 强可删(聊天 0.070、文件截图 0.076、文档/票据 0.083~0.101)；旋转 3° 的副本 margin +0.031，故 mid 定 0.035，low 档留出安全边。
THRESHOLDS = {"marginMid": 0.035, "marginHigh": 0.055, "marginCertain": 0.085, "dupCosine": 0.93}


def f32b64(a: np.ndarray) -> str:
    return base64.b64encode(np.asarray(a, dtype="<f4").tobytes()).decode()


def main():
    from tokenizers import Tokenizer
    import onnxruntime as ort
    tok = Tokenizer.from_file(os.path.join(T.D, "tokenizer.json"))
    ts = ort.InferenceSession(os.path.join(T.D, "onnx_text_model_int8.onnx"), providers=["CPUExecutionProvider"])
    classes = list(T.PROTOTYPES.keys())
    prompts_vec, prompt_text = {}, {}
    for c in classes:
        ids = []
        for p in T.PROTOTYPES[c]:
            r = tok.encode(p).ids[:T.SEQ]
            ids.append(r + [T.PAD_ID] * (T.SEQ - len(r)))
        pool = ts.run(None, {"input_ids": np.array(ids, dtype=np.int64)})[1]
        v = T.l2(pool)
        prompts_vec[c] = [f32b64(x) for x in v]
        prompt_text[c] = T.PROTOTYPES[c]

    proto = {
        "model": "siglip-base-patch16-224-int8",
        "embeddingDim": T.DIM,
        "classes": [c for c in classes if c != "keep"],
        "labelsZh": T.CLASS_ZH,
        "thresholds": THRESHOLDS,
        "prompTexts": prompt_text,
        "promptVectors": prompts_vec,
    }
    with open(os.path.join(ASSETS, "prototypes.json"), "w", encoding="utf-8") as f:
        json.dump(proto, f, ensure_ascii=False)
    print("prototypes.json", os.path.getsize(os.path.join(ASSETS, "prototypes.json")), "bytes")

    # 测试集
    ps = T.photos()
    base = Image.open(ps[0]).convert("RGB")
    tests = [(os.path.basename(p), Image.open(p)) for p in ps]
    tests += [("chat_screenshot", T.make_chat()), ("document", T.make_doc()), ("meme", T.make_meme()),
              ("blank_black", T.make_blank()), ("overexposed", T.make_over()),
              ("blurry", base.filter(ImageFilter.GaussianBlur(radius=14))),
              ("near_dup", base.resize((int(base.width * .86), int(base.height * .86)), Image.BICUBIC).resize(base.size)),
              ("rotated_copy", base.rotate(3, expand=False))]
    m = T.Model()
    rows = []
    P = {c: np.stack([np.frombuffer(base64.b64decode(b), dtype="<f4") for b in prompts_vec[c]]) for c in classes}
    for name, img in tests:
        e = m.embed(img)  # L2 normalized float32
        sc = {c: float((P[c] @ e).max()) for c in classes}
        best = max((c for c in classes if c != "keep"), key=lambda c: sc[c])
        margin = sc[best] - sc["keep"]
        half = e.astype(np.float16)  # 模拟手机端 fp16 存储
        en = half.astype(np.float32); en /= np.linalg.norm(en)
        sc16 = {c: float((P[c] @ en).max()) for c in classes}
        best16 = max((c for c in classes if c != "keep"), key=lambda c: sc16[c])
        print(f"{name:18s} best={best:10s} margin={margin:+.3f}  | fp16 best={best16}")
        rows.append({"name": name, "vecFp16": base64.b64encode(half.astype("<f2").tobytes()).decode(),
                     "bestClass": best, "margin": round(margin, 4), "dupCosToBase": float(en @ e)})
    # 额外记录 base 与 near_dup 的余弦
    with open(os.path.join(TESTRES, "test_vectors.json"), "w", encoding="utf-8") as f:
        json.dump({"vectors": rows}, f, ensure_ascii=False)
    print("test_vectors.json written:", len(rows), "rows")


if __name__ == "__main__":
    main()
