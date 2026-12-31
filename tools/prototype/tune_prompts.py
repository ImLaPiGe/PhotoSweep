"""提示词标定脚本：在本地评测图（eval_imgs/）上对比不同提示词集合，选优后再写回 trial_siglip.py。

用法: python tune_prompts.py [--cache]
说明: eval_imgs/ 是仅用于标定的本地样例（生成图 + picsum 真实照片 + 系统壁纸），不入库不打包。
"""
import os, sys, json
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import trial_siglip as T  # noqa: E402

EVAL_DIR = os.path.join(HERE, "eval_imgs")
CACHE = os.path.join(HERE, "out", "eval_embeds.npz")
# 期望家族：keep 表示不该命中的正常照片/插画；其余为应命中的可删类（具体子类允许近义）
EXPECT = {
    "anime_wallpaper": "keep", "dinner_photo": "keep", "win_wallpaper": "keep",
    "picsum_1015": "keep", "picsum_1018": "keep", "picsum_1025": "keep",
    "picsum_1062": "keep", "picsum_1080": "keep",
    "chat_screen": "chat", "filemanager_screen": "screenshot", "qr_screen": "screenshot",
    "textbook_photo": "doc", "form_photo": "doc", "receipt_photo": "doc",
    "cat_meme": "meme", "blurry_photo": "blurry",
    "black_photo": "blank", "overexposed_photo": "blank",
}


def embed_all():
    os.makedirs(os.path.dirname(CACHE), exist_ok=True)
    names = sorted(os.path.splitext(f)[0] for f in os.listdir(EVAL_DIR) if f.lower().endswith((".jpg", ".png", ".jpeg", ".webp")))
    if os.path.exists(CACHE):
        z = np.load(CACHE)
        if set(z.files) >= set(names):
            return {n: z[n] for n in names}
    m = T.Model()
    out = {n: m.embed(Image.open(os.path.join(EVAL_DIR, n + ".jpg")).convert("RGB")) for n in names}
    np.savez(CACHE, **out)
    return out


def text_vecs(prompts):
    import onnxruntime as ort
    from tokenizers import Tokenizer
    tok = Tokenizer.from_file(os.path.join(T.D, "tokenizer.json"))
    ts = ort.InferenceSession(os.path.join(T.D, "onnx_text_model_int8.onnx"), providers=["CPUExecutionProvider"])
    out = {}
    for cls, ps in prompts.items():
        ids = []
        for p in ps:
            r = tok.encode(p).ids[:T.SEQ]
            ids.append(r + [T.PAD_ID] * (T.SEQ - len(r)))
        pool = ts.run(None, {"input_ids": np.array(ids, dtype=np.int64)})[1]
        out[cls] = T.l2(pool)
    return out


def evaluate(name, prompts, embeds, th):
    V = text_vecs(prompts)
    classes = list(prompts.keys())
    print(f"\n===== {name} =====")
    rows = []
    for img, exp in EXPECT.items():
        e = embeds[img]
        sc = {c: float((V[c] @ e).max()) for c in classes}
        best = max((c for c in classes if c != "keep"), key=lambda c: sc[c])
        margin = sc[best] - sc["keep"]
        tier = 1 if margin >= th[2] else 2 if margin >= th[1] else 3 if margin >= th[0] else 0
        hit = (exp == "keep" and tier == 0) or (exp != "keep" and tier > 0)
        rows.append((img, exp, best, sc[best], sc["keep"], margin, tier, hit))
    for img, exp, best, bs, ks, margin, tier, hit in rows:
        flag = "OK " if hit else "BAD"
        print(f"{flag} {img:22s} exp={exp:10s} best={best:10s} s={bs:.3f} keep={ks:.3f} margin={margin:+.3f} tier={tier}")
    keep_m = [r[5] for r in rows if r[1] == "keep"]
    pos_m = {r[1]: r[5] for r in rows if r[1] != "keep"}
    print(f"keep max margin={max(keep_m):+.3f} | positives: " + " ".join(f"{k}={v:+.3f}" for k, v in pos_m.items()))
    return rows


TH_OLD = (0.028, 0.055, 0.085)

V2 = {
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

if __name__ == "__main__":
    embeds = embed_all()
    evaluate("baseline(v1)", T.PROTOTYPES, embeds, TH_OLD)
    evaluate("candidate(v2)", V2, embeds, TH_OLD)
