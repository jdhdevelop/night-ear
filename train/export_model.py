#!/usr/bin/env python3
"""把训练好的随机森林导出成紧凑二进制，供 Android App 端纯 Java 读取。

用法：
    python train/export_model.py                          # 默认 train/models/grind.joblib -> assets/grind.model
    python train/export_model.py <joblib> <输出.model>

格式（小端 little-endian）：
    magic      4 字节   'NTF1'
    version    4 字节   int32 = 1
    n_trees    4 字节   int32
    n_feats    4 字节   int32
    n_classes  2 字节   int16
    类别标签   每条: 2字节长度 + UTF-8 字节（本模型 2 条: grind/other）
    每棵树：
      n_nodes  4 字节 int32
      每节点 24 字节:
        feature_index  int32   内部节点=特征下标; 叶子=-1
        threshold      float32 内部节点=分裂阈值
        left           int32   左子节点下标; 叶子=-1
        right          int32   右子节点下标; 叶子=-1
        value0         float32 样本属于 classes_[0] 的比例（叶子有意义）
        value1         float32 样本属于 classes_[1] 的比例（叶子有意义）

推理：从节点0开始，feature_index>=0 时取 feat[feature_index] 与 threshold 比较，
      小于走 left 否则走 right；到叶子取 value0/value1 即两类概率，按树数求平均。
"""
import sys, os, struct
import joblib

MAGIC = b"NTF1"
VERSION = 1


def export(joblib_path, out_path):
    bundle = joblib.load(joblib_path)
    model = bundle["model"]
    feats = bundle["feat_names"]
    classes = [str(c) for c in model.classes_]

    buf = bytearray()
    buf += MAGIC
    buf += struct.pack("<ii", VERSION, len(model.estimators_))
    buf += struct.pack("<i", len(feats))
    buf += struct.pack("<h", len(classes))
    for c in classes:
        b = c.encode("utf-8")
        buf += struct.pack("<h", len(b)) + b

    for tree in model.estimators_:
        t = tree.tree_
        n = t.node_count
        buf += struct.pack("<i", n)
        for i in range(n):
            fi = int(t.feature[i])
            thr = float(t.threshold[i])
            ch = t.children_left[i], t.children_right[i]
            left, right = int(ch[0]), int(ch[1])
            v = t.value[i].reshape(-1)
            v0 = float(v[0]) if len(v) > 0 else 0.0
            v1 = float(v[1]) if len(v) > 1 else 0.0
            buf += struct.pack("<i f i i f f".replace(" ", ""), fi, thr, left, right, v0, v1)

    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(buf)

    print(f"已导出 {out_path}")
    print(f"  树数 {len(model.estimators_)} · 特征 {len(feats)} · 类别 {classes}")
    print(f"  节点总数 {sum(t.tree_.node_count for t in model.estimators_)}")
    print(f"  文件大小 {len(buf)/1024:.1f} KB")
    return out_path


if __name__ == "__main__":
    src = sys.argv[1] if len(sys.argv) > 1 else "train/models/grind.joblib"
    here = os.path.dirname(os.path.abspath(__file__))
    root = os.path.dirname(here)
    src = src if os.path.isabs(src) else os.path.join(root, src)
    default_out = os.path.join(root, "assets", "grind.model")
    dst = sys.argv[2] if len(sys.argv) > 2 else default_out
    dst = dst if os.path.isabs(dst) else os.path.join(root, dst)
    export(src, dst)
