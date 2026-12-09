#!/usr/bin/env python3
"""夜听模型推理：拿落盘的随机森林，对新一晚的音频做磨牙检测。

用法：
    python train/infer.py <新数据目录>                       # 默认用 train/models/grind.joblib
    python train/infer.py <新数据目录> --model 指定模型
    python train/infer.py <新数据目录> --threshold 0.55        # 调判定阈值
    python train/infer.py <新数据目录> --out 推理结果.tsv

输入目录支持三种：
  1. 完整导出目录：clips/ + manifest.tsv（或 manifest.labeled.tsv）
  2. 只有 clips/ 的目录
  3. 直接指到一堆 wav 的文件夹

输出：
  - 控制台摘要：总段数、判磨牙数、时间分布、最高置信片段
  - TSV：每段一行，含文件名、时间、概率、判定、时长

依赖同 train.py。
"""
import sys, os, csv, glob, argparse
import numpy as np
import joblib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from train import window_features, wav_features, WIN_FEAT_NAMES, FEAT_NAMES

DEFAULT_MODEL = os.path.join(os.path.dirname(os.path.abspath(__file__)), "models", "grind.joblib")


def find_clips(data_dir):
    """返回 [(绝对路径, 相对标识)]，兼容多种目录布局。"""
    clip_dir = os.path.join(data_dir, "clips")
    base = clip_dir if os.path.isdir(clip_dir) else data_dir
    # Windows 文件系统不区分大小写，*.wav 和 *.WAV 会重复命中，用集合去重
    files = sorted(set(glob.glob(os.path.join(base, "*.wav")) +
                       glob.glob(os.path.join(base, "*.WAV"))))
    if not files:
        # 再向下找一层（新数据可能是 zip 解包后多套了一层）
        subs = [d for d in glob.glob(os.path.join(data_dir, "*")) if os.path.isdir(d)]
        for d in subs:
            files = sorted(glob.glob(os.path.join(d, "*.wav")))
            if files:
                base = d
                break
    return [(p, os.path.basename(p)) for p in files]


def load_time_map(data_dir):
    """尽量从 manifest 里读每段的起始时间和时长，读不到就从文件名挑时间戳。"""
    out = {}
    for name in ("manifest.labeled.tsv", "manifest.tsv"):
        path = os.path.join(data_dir, name)
        if not os.path.exists(path):
            continue
        with open(path, encoding="utf-8") as f:
            for r in csv.DictReader(f, delimiter="\t"):
                out[r["file"]] = (r.get("time", ""), r.get("duration_ms", ""))
        if out:
            break
    return out


def vectorize(path, feat_names, feature_mode):
    f = window_features(path) if feature_mode == "window" else wav_features(path)
    if f is None:
        return None
    # 严格按训练时的特征顺序，缺的补 0
    return np.array([float(f.get(k, 0.0)) for k in feat_names])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("data_dir", help="新一晚的音频目录")
    ap.add_argument("--model", default=DEFAULT_MODEL, help="模型路径")
    ap.add_argument("--threshold", type=float, default=0.5, help="判磨牙的概率阈值（默认 0.5）")
    ap.add_argument("--night", default="", help="只测某一夜（YYYY-MM-DD，当日12点至次日12点）")
    ap.add_argument("--out", default="", help="结果 TSV 路径（默认写在数据目录下）")
    args = ap.parse_args()

    if not os.path.exists(args.model):
        print(f"找不到模型：{args.model}\n先跑：python train/train.py <数据集目录> --binary --save-model {args.model}")
        sys.exit(1)

    bundle = joblib.load(args.model)
    model = bundle["model"]
    feat_names = bundle["feat_names"]
    mode = bundle.get("feature_mode", "window")
    clips = find_clips(args.data_dir)
    if not clips:
        print(f"没找到 wav：{args.data_dir}")
        sys.exit(1)

    if args.night:
        import datetime
        def clip_night(name):
            ms = int(name.split("_")[0])
            t = datetime.datetime.fromtimestamp(ms / 1000)
            d = t.date() if t.hour >= 12 else t.date() - datetime.timedelta(days=1)
            return d.isoformat()
        clips = [(p, n) for p, n in clips if clip_night(n) == args.night]
        if not clips:
            print(f"夜晚 {args.night} 没有片段。可用：")
            print("  " + ", ".join(sorted({clip_night(n) for _, n in find_clips(args.data_dir)})))
            sys.exit(1)

    tmap = load_time_map(args.data_dir)
    rows = []
    probs = []
    for path, name in clips:
        v = vectorize(path, feat_names, mode)
        if v is None:
            continue
        p = float(model.predict_proba(v.reshape(1, -1))[0, list(model.classes_).index("grind")])
        t, dur = tmap.get(name, ("", ""))
        rows.append({
            "file": name,
            "time": t or name.split("_")[0],
            "duration_ms": dur,
            "p_grind": f"{p:.4f}",
            "pred": "grind" if p >= args.threshold else "other",
        })
        probs.append(p)

    if not rows:
        print("没有可用片段。")
        sys.exit(1)

    out = args.out or os.path.join(args.data_dir, "infer结果.tsv")
    with open(out, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["file", "time", "duration_ms", "p_grind", "pred"], delimiter="\t")
        w.writeheader()
        w.writerows(rows)

    grind = [r for r in rows if r["pred"] == "grind"]
    print(f"\n{'=' * 56}")
    print(f"  推理完成 · {len(rows)} 段 · 阈值 {args.threshold}")
    print(f"{'=' * 56}")
    print(f"判定磨牙：{len(grind)} 段（{100 * len(grind) / len(rows):.1f}%）")
    print(f"概率分布：均值 {np.mean(probs):.3f}  中位 {np.median(probs):.3f}  最大 {np.max(probs):.3f}")
    if grind:
        print("\n置信度最高的片段（建议优先回听核对）：")
        for r in sorted(grind, key=lambda x: -float(x["p_grind"]))[:15]:
            print(f"  {r['p_grind']}  {r['time']}  {r['file']}")
    print(f"\n结果 TSV：{out}")


if __name__ == "__main__":
    main()
