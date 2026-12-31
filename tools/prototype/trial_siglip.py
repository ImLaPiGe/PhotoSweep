"""
试运行脚本（PC 端，非交付物）：SigLIP-base-patch16-224 int8
1) 校验图像-文本对齐与近重复余弦；
2) 导出安卓端要用的 prototypes.json（每类原型向量，float32 base64）。

用法: python trial_siglip.py
"""
import base64, io, json, os, time, urllib.request
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
import onnxruntime as ort
from tokenizers import Tokenizer

HERE = os.path.dirname(os.path.abspath(__file__))
# SigLIP 模型目录：优先环境变量 SIGLIP_DIR，其次 tools/prototype/model_dl/（见 README「模型与资源复现」）
D = os.environ.get("SIGLIP_DIR") or os.path.join(HERE, "model_dl")
IMG_DIR = os.path.join(HERE, "imgs")
OUT_DIR = os.path.join(HERE, "out")
os.makedirs(IMG_DIR, exist_ok=True); os.makedirs(OUT_DIR, exist_ok=True)

# 已用 dequant_conv.py 把唯一的 ConvInteger 节点改为 DequantizeLinear+fp32 Conv（安卓 ORT 不支持 ConvInteger）
VISION = os.path.join(D, "onnx_vision_model_int8_convfp32.onnx")
TEXT = os.path.join(D, "onnx_text_model_int8.onnx")
TOK = os.path.join(D, "tokenizer.json")
SIZE, SEQ, DIM = 224, 64, 768
PAD_ID = 1  # </s>

# v3 提示词：在 tools/prototype/eval_imgs 真实感样例上调过（tune_prompts.py）。
# 关键改动：keep 补全「插画/动漫壁纸/系统壁纸」等非实拍但应保留的图；各类补齐真实场景说法；
# blank 去掉易误伤深色壁纸的泛化描述，改为止疼式「全黑/全白」；过曝只覆盖无主体的过曝。
PROTOTYPES = {
    "keep": [
        "a photo of people, friends or family",
        "a selfie of a person smiling at the camera",
        "a portrait photo of a person",
        "a photo of a landscape, mountains, beach or sunset",
        "a photo of food on a table",
        "a photo of a pet, a cat or a dog",
        "a photo of a building, a street or a city",
        "a photo of a car, a train or a vehicle",
        "a photo of flowers, trees or plants",
        "a photo of an indoor room or home",
        "a night scene photo with lights",
        "a photo of the sky, clouds, stars or space",
        "an anime illustration of a character",
        "a colorful digital art wallpaper",
        "a painting or an artwork",
        "an abstract colorful background",
        "a default windows desktop wallpaper",
    ],
    "screenshot": [
        "a screenshot of a smartphone screen showing an app interface",
        "a screenshot of a mobile app with menus, icons and buttons",
        "a screenshot of a file manager or a settings list on a phone",
        "a screenshot of a webpage or an online article",
        "a screenshot of a QR code or a payment page",
        "a screenshot of an online shopping order page",
        "a screenshot of a phone screen with a status bar and navigation bar",
        "a screenshot of a mobile payment page with a large QR code in the center",
    ],
    "chat": [
        "a screenshot of a chat conversation with message bubbles on a phone",
        "a screenshot of a messaging app with green and white chat bubbles",
        "a screenshot of a text message conversation between two people",
        "a screenshot of a group chat with many messages",
        "a screenshot of a chat with download links and web links",
    ],
    "doc": [
        "a photo of a printed page of a textbook or study notes",
        "a photo of a paper document with printed text",
        "a photo of a form, a worksheet or a table on paper",
        "a photo of a paper receipt, an invoice or a bill",
        "a scanned document page or a PDF page",
        "a photo of a certificate, a contract or an ID document",
        "a photo of a printed English textbook page",
    ],
    "meme": [
        "an internet meme with bold caption text at the top and bottom",
        "a funny reaction image with text overlay",
        "a cartoon sticker with a funny caption",
        "a funny cat meme picture with English words",
        "a joke image shared in a group chat",
    ],
    "blurry": [
        "a blurry out-of-focus photo",
        "a motion blurred photo",
        "a blurry photo with nothing in focus",
        "a shaky blurry snapshot taken by accident",
        "a low quality blurry photo",
        "a very blurry out-of-focus photo with no sharp details anywhere",
        "a completely out-of-focus street photo",
    ],
    "blank": [
        "a completely black photo with nothing visible",
        "a pitch dark accidental photo with the lens covered",
        "a pure white completely overexposed photo",
        "a blank white screen or a blank white image with nothing on it",
        "a featureless solid color image with no subject",
        "an accidental photo of a pocket, all dark and blurry",
        "a photo that is way too bright and overexposed, almost all white",
        "an overexposed selfie of a person, face washed out and almost invisible in white light",
    ],
}

CLASS_ZH = {
    "screenshot": "手机/网页截图", "chat": "聊天记录截图", "doc": "文档/票据/证件翻拍",
    "meme": "表情包/梗图", "blurry": "模糊失焦", "blank": "黑屏/过曝/误拍",
}


def l2(x):
    return x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-12)


def preprocess(img: Image.Image) -> np.ndarray:
    im = img.convert("RGB").resize((SIZE, SIZE), Image.BICUBIC)
    a = (np.asarray(im, dtype=np.float32) / 255.0 - 0.5) / 0.5
    return a.transpose(2, 0, 1)


def text_embeddings():
    tok = Tokenizer.from_file(TOK)
    ts = ort.InferenceSession(TEXT, providers=["CPUExecutionProvider"])
    out = {}
    for cls, prompts in PROTOTYPES.items():
        ids = []
        for p in prompts:
            row = tok.encode(p).ids[:SEQ]
            ids.append(row + [PAD_ID] * (SEQ - len(row)))
        pool = ts.run(None, {"input_ids": np.array(ids, dtype=np.int64)})[1]
        out[cls] = l2(l2(pool).mean(axis=0, keepdims=True))[0].astype(np.float32)
    return out


class Model:
    def __init__(self):
        so = ort.SessionOptions(); so.intra_op_num_threads = os.cpu_count() or 4
        self.s = ort.InferenceSession(VISION, so, providers=["CPUExecutionProvider"])

    def embed(self, img):
        return l2(self.s.run(None, {"pixel_values": preprocess(img)[None]})[1])[0].astype(np.float32)


def font(sz):
    try:
        return ImageFont.load_default(size=sz)
    except Exception:
        return ImageFont.load_default()


def make_chat():
    w, h = 720, 1280
    im = Image.new("RGB", (w, h), (237, 237, 237)); d = ImageDraw.Draw(im)
    d.rectangle([0, 0, w, 96], fill=(245, 245, 245))
    d.text((w // 2 - 90, 28), "Family Chat", fill=(20, 20, 20), font=font(36))
    f = font(30)
    for (x, y, bw, bh, col) in [(40, 120, 520, 60, (255, 255, 255)), (200, 210, 480, 110, (149, 236, 105)),
                                (40, 350, 560, 160, (255, 255, 255)), (200, 540, 480, 60, (149, 236, 105)),
                                (40, 630, 520, 120, (255, 255, 255)), (200, 780, 480, 110, (149, 236, 105)),
                                (40, 920, 560, 140, (255, 255, 255)), (200, 1090, 480, 60, (149, 236, 105))]:
        d.rounded_rectangle([x, y, x + bw, y + bh], radius=18, fill=col)
        for k in range(bh // 40):
            d.text((x + 22, y + 16 + k * 38), "hello how are you doing today", fill=(40, 40, 40), font=f)
    d.rectangle([0, h - 90, w, h], fill=(250, 250, 250)); d.rectangle([40, h - 70, w - 160, h - 20], outline=(190, 190, 190), width=3)
    return im


def make_doc():
    w, h = 900, 1200
    im = Image.new("RGB", (w, h), (250, 249, 244)); d = ImageDraw.Draw(im)
    d.rectangle([60, 60, w - 60, h - 60], outline=(60, 60, 60), width=4)
    d.text((w // 2 - 130, 120), "INVOICE  NO. 2026-118", fill=(20, 20, 20), font=font(40))
    f = font(26)
    for i in range(26):
        txt = "Item description and amount .................. 128.00" if i % 5 else "------------------------------------------------------------"
        d.text((110, 230 + i * 36), txt, fill=(45, 45, 45), font=f)
    return im


def make_meme():
    im = Image.new("RGB", (800, 800), (30, 110, 180)); d = ImageDraw.Draw(im)
    d.ellipse([260, 260, 540, 540], fill=(250, 220, 60)); d.pieslice([300, 330, 500, 500], 0, 180, fill=(40, 40, 40))
    d.text((60, 40), "WHEN THE CODE COMPILES", fill=(255, 255, 255), font=font(50))
    d.text((120, 680), "ON THE FIRST TRY", fill=(255, 255, 255), font=font(56))
    return im


def make_blank():
    return Image.fromarray((np.random.default_rng(0).normal(6, 2.5, (1200, 900, 3))).clip(0, 255).astype(np.uint8))


def make_over():
    return Image.fromarray((np.random.default_rng(1).normal(247, 3, (1200, 900, 3))).clip(0, 255).astype(np.uint8))


def photos():
    names = [("photo_1.jpg", 1015), ("photo_2.jpg", 1018), ("photo_3.jpg", 1080), ("photo_4.jpg", 1062), ("photo_5.jpg", 1025)]
    ps = []
    for n, s in names:
        p = os.path.join(IMG_DIR, n)
        if not os.path.exists(p) or os.path.getsize(p) < 10000:
            req = urllib.request.Request(f"https://picsum.photos/seed/{s}/1200/900", headers={"User-Agent": "Mozilla/5.0"})
            with urllib.request.urlopen(req, timeout=30) as r, open(p, "wb") as f:
                f.write(r.read())
        ps.append(p)
    return ps


def main():
    t0 = time.time()
    proto = text_embeddings()
    classes = list(proto.keys())
    P = np.stack([proto[c] for c in classes])
    print("classes:", classes)
    print("text-text cos (different classes):")
    print(np.round(P @ P.T, 3))

    ps = photos()
    base = Image.open(ps[0]).convert("RGB")
    tests = [(os.path.basename(p), Image.open(p)) for p in ps]
    tests += [("chat_screenshot", make_chat()), ("document", make_doc()), ("meme", make_meme()),
              ("blank_black", make_blank()), ("overexposed", make_over()),
              ("blurry", base.filter(ImageFilter.GaussianBlur(radius=14))),
              ("near_dup", base.resize((int(base.width * .86), int(base.height * .86)), Image.BICUBIC).resize(base.size)),
              ("rotated_copy", base.rotate(3, expand=False))]
    m = Model()
    E = {}
    print("\n== 打分（top1 可删类 / keep / margin = 可删分 - keep 分）==")
    for name, img in tests:
        e = m.embed(img); E[name] = e
        sc = P @ e
        k = dict(zip(classes, [float(x) for x in sc]))
        best = max((c for c in classes if c != "keep"), key=lambda c: k[c])
        print(f"{name:20s} best={best:10s} {k[best]:.3f}  keep={k['keep']:.3f}  margin={k[best]-k['keep']:+.3f}  | "
              + " ".join(f"{c}={k[c]:.3f}" for c in classes if c != "keep"))
    print("\n== 近重复余弦 ==")
    for a, b in [("photo_1.jpg", "near_dup"), ("photo_1.jpg", "rotated_copy"), ("photo_1.jpg", "blurry"),
                 ("photo_1.jpg", "photo_2.jpg"), ("photo_1.jpg", "photo_3.jpg"), ("photo_1.jpg", "photo_4.jpg"),
                 ("photo_1.jpg", "photo_5.jpg"), ("chat_screenshot", "document"), ("chat_screenshot", "meme")]:
        print(f"  {a:16s} vs {b:16s} = {float(E[a] @ E[b]):.4f}")
    # 近重复分布：全部两两
    names = [t[0] for t in tests]
    M = np.stack([E[n] for n in names]); S = M @ M.T
    print("\n每张图最相似的另一张：")
    for i, n in enumerate(names):
        row = S[i].copy(); row[i] = -1; j = int(row.argmax())
        print(f"  {n:20s} -> {names[j]:20s} {row[j]:.4f}")

    # 导出
    export = {
        "model": "siglip-base-patch16-224-int8",
        "embeddingDim": DIM,
        "classes": [c for c in classes if c != "keep"],
        "labelsZh": CLASS_ZH,
        "prototypes": {c: base64.b64encode(proto[c].astype("<f4").tobytes()).decode() for c in classes},
    }
    with open(os.path.join(OUT_DIR, "prototypes.json"), "w", encoding="utf-8") as f:
        json.dump(export, f, ensure_ascii=False)
    print("\nprototypes.json:", os.path.getsize(os.path.join(OUT_DIR, "prototypes.json")), "bytes, total %.1fs" % (time.time() - t0))


if __name__ == "__main__":
    main()
