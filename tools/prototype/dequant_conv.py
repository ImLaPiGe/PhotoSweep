"""把视觉塔 int8 模型里唯一的 ConvInteger 节点（patch_embedding 卷积）改写为等价浮点子图。

原因：onnxruntime-android 1.20 的 CPU EP 建会话时对 ConvInteger(10) 报 ORT_NOT_IMPLEMENTED，
其余 77 个 MatMulInteger 与该节点无关。改写方式保持数值路径一致：
  DynamicQuantizeLinear(原样保留) → DequantizeLinear(反量化激活) → Conv(x_dq, W_fp32) → 原最终输出
其中 W_fp32 = (W_int8 - zero_point) * weight_scale，卷积权重本来就是 per-tensor 对称 int8。
用法: python dequant_conv.py <src.onnx> <dst.onnx>
"""
import sys

import numpy as np
import onnx
from onnx import helper, numpy_helper

SRC, DST = sys.argv[1], sys.argv[2]
m = onnx.load(SRC)
g = m.graph
inits = {i.name: i for i in g.initializer}

W_Q = "vision_model.embeddings.patch_embedding.weight_quantized"
W_SCALE = "vision_model.embeddings.patch_embedding.weight_scale"
W_ZP = "vision_model.embeddings.patch_embedding.weight_zero_point"
CONV = "/vision_model/embeddings/patch_embedding/Conv_quant"
CAST = "/vision_model/embeddings/patch_embedding/Conv_output_0_output_quantized_cast"
MUL_SCALES = "/vision_model/embeddings/patch_embedding/Conv_quant_scales_mul"
MUL_OUT = "/vision_model/embeddings/patch_embedding/Conv_quant_output_scale_mul"

w = numpy_helper.to_array(inits[W_Q]).astype(np.float32)
ws = numpy_helper.to_array(inits[W_SCALE]).astype(np.float32)
wz = numpy_helper.to_array(inits[W_ZP]).astype(np.float32)
w_f = (w - wz) * ws
print("dequantized weight:", w_f.shape, "scale", float(ws))

conv = next(n for n in g.node if n.name == CONV and n.op_type == "ConvInteger")
mul_out = next(n for n in g.node if n.name == MUL_OUT and n.op_type == "Mul")
final_out = mul_out.output[0]

to_remove = {CAST, MUL_SCALES, MUL_OUT, CONV}
removed_outputs = set()
for n in g.node:
    if n.name in to_remove:
        removed_outputs.update(n.output)
removed_outputs.discard(final_out)
for n in g.node:
    if n.name in to_remove:
        continue
    for x in n.input:
        assert x not in removed_outputs, f"{n.name} still uses {x}"
for o in g.output:
    assert o.name not in removed_outputs and o.name != final_out

W_NEW = "vision_model.embeddings.patch_embedding.weight_fp32"
X_DQ = "pixel_values_dequantized"
g.initializer.append(numpy_helper.from_array(w_f, W_NEW))

# DynamicQuantizeLinear 输出： [quantized(uint8), scale(float), zero_point(uint8)]
dq_node = next(n for n in g.node if n.name == "pixel_values_QuantizeLinear")
xq, x_scale, x_zp = dq_node.output
dequant = helper.make_node("DequantizeLinear", [xq, x_scale, x_zp], [X_DQ], name="pixel_values_DequantizeLinear")
conv_f = helper.make_node(
    "Conv", [X_DQ, W_NEW], [final_out],
    name="patch_embedding_conv_fp32",
    auto_pad="VALID", dilations=[1, 1], group=1, kernel_shape=[16, 16], strides=[16, 16],
)

new_nodes = []
for n in g.node:
    if n.name in to_remove:
        # 在 ConvInteger 原位置插入 DequantizeLinear → Conv
        if n.name == CONV:
            new_nodes.append(dequant)
            new_nodes.append(conv_f)
        continue
    new_nodes.append(n)
del g.node[:]
g.node.extend(new_nodes)

used = {x for n in g.node for x in n.input} | {o.name for o in g.output}
keep = [i for i in g.initializer if i.name in used or i.name not in (W_Q, W_SCALE, W_ZP)]
del g.initializer[:]
g.initializer.extend(keep)

onnx.checker.check_model(m)
onnx.save(m, DST)
print("saved", DST, "nodes:", len(g.node), "inits:", len(g.initializer))
