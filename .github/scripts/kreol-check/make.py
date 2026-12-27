"""Makes the tiny stand-in for the Kreol model that release-check.sh uses: whatever it hears, it writes "mo pe ale".
It uses the same special operations as the real model, which is private and never part of this repository."""
import os
import numpy as np
from onnx import TensorProto, checker, helper, numpy_helper, save

here = os.path.dirname(os.path.abspath(__file__))
signs = ["<s>", "▁", "'", "-"] + [chr(c) for c in range(97, 123)] + [f"<unused{i}>" for i in range(30, 42)]
row = [signs.index("▁" if c == " " else "<s>" if c == "_" else c) for c in "_mo pe ale_"]
scores = np.full((1, len(row), len(signs)), -9, "float32")
scores[0, range(len(row)), row] = 9
c = [numpy_helper.from_array(a, n) for a, n in [
    (scores, "scores"), (np.array([[0]], "int8"), "zero"), (np.array(0, "int8"), "none"), (np.array([1, 1, 1], "int64"), "one"),
    (np.array([0, -1, 1], "int64"), "flat")]]
n = [helper.make_node("Reshape", ["x", "flat"], ["f"]), helper.make_node("ReduceMax", ["f"], ["top"], axes=[1], keepdims=1),
     helper.make_node("Reshape", ["top", "two"], ["m"]),
     helper.make_node("DynamicQuantizeLinear", ["m"], ["q", "scale", "point"]), helper.make_node("MatMulInteger", ["q", "zero", "point", "none"], ["i"]),
     helper.make_node("Cast", ["i"], ["z"], to=TensorProto.FLOAT), helper.make_node("Reshape", ["z", "one"], ["nothing"]),
     helper.make_node("Add", ["scores", "nothing"], ["logits"])]
c.append(numpy_helper.from_array(np.array([1, 1], "int64"), "two"))
g = helper.make_graph(n, "check", [helper.make_tensor_value_info("x", TensorProto.FLOAT, ["N", "T"])],
                      [helper.make_tensor_value_info("logits", TensorProto.FLOAT, [1, len(row), len(signs)])], c)
m = helper.make_model(g, opset_imports=[helper.make_opsetid("", 17)], ir_version=8)
helper.set_model_props(m, {"model_type": "omnilingual-asr", "comment": "VREC Kreol Morisien"})
checker.check_model(m)
save(m, os.path.join(here, "model.int8.onnx"))
open(os.path.join(here, "tokens.txt"), "w").write("".join(f"{s} {i}\n" for i, s in enumerate(signs)))
