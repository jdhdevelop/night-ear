#!/usr/bin/env python3
"""夜听训练脚本：从导出的 ZIP 读片段，提特征，训练分类器，出评估报告。

用法：
    python train/train.py <数据集目录>
    python train/train.py <数据集目录> --binary       # 只做 磨牙 vs 其他

依赖：numpy scipy scikit-learn soundfile（见项目 requirements）
"""
import sys, csv, os, argparse
import numpy as np
import soundfile as sf
from scipy.signal import stft
from scipy.fft import dct
from sklearn.ensemble import RandomForestClassifier
from sklearn.model_selection import GroupKFold, cross_val_predict
from sklearn.metrics import classification_report, confusion_matrix, balanced_accuracy_score

LABELS = ["snore", "grind", "voice", "other"]
NAMES = {"snore": "鼾声", "grind": "磨牙", "voice": "人声", "other": "其他"}


def load_manifest(dataset):
    # 优先读打标台导出的清单（含人工标签、exclude、已删片段过滤），否则退回原始清单
    labeled = os.path.join(dataset, "manifest.labeled.tsv")
    path = labeled if os.path.exists(labeled) else os.path.join(dataset, "manifest.tsv")
    with open(path, encoding="utf-8") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    return rows, path


def wav_features(path, sr_target=16000, n_mfcc=13):
    """从 WAV 提一组通用声学特征，无需任何预训练模型。"""
    y, sr = sf.read(path)
    if y.ndim > 1:
        y = y.mean(axis=1)
    if len(y) < 512:
        return None

    # 统一到 16k
    if sr != sr_target:
        n = int(len(y) * sr_target / sr)
        idx = (np.arange(n) * sr / sr_target).astype(int)
        y = y[idx]
        sr = sr_target

    # 去直流 + 峰值归一
    y = y - y.mean()
    peak = np.max(np.abs(y)) or 1.0
    y = y / peak

    feats = {}

    # 1) 时域能量与波动
    rms = np.sqrt(np.mean(y ** 2))
    frame = 320
    frames = [y[i:i + frame] for i in range(0, len(y) - frame + 1, frame)]
    frame_rms = np.array([np.sqrt(np.mean(f ** 2)) for f in frames]) if frames else np.array([rms])
    feats["rms"] = rms
    feats["rms_cv"] = float(np.std(frame_rms) / (np.mean(frame_rms) + 1e-9))

    # 2) 过零率
    feats["zcr"] = float(np.mean(np.abs(np.diff(np.sign(y))) > 0))

    # 3) 频谱：质心、带宽、平坦度、高低频能量比
    f, t, Z = stft(y, fs=sr, nperseg=512, noverlap=256)
    S = np.abs(Z) ** 2
    power = S.mean(axis=1)
    total = power.sum() + 1e-9
    feats["centroid"] = float((f * power).sum() / total)
    feats["bandwidth"] = float(np.sqrt(((f - feats["centroid"]) ** 2 * power).sum() / total))
    feats["flatness"] = float(np.exp(np.log(power + 1e-9).mean()) / (power.mean() + 1e-9))
    feats["low_ratio"] = float(power[f < 1000].sum() / total)
    feats["mid_ratio"] = float(power[(f >= 1000) & (f < 4000)].sum() / total)
    feats["high_ratio"] = float(power[f >= 4000].sum() / total)

    # 4) MFCC（手写：mel 滤波器组 + DCT），人声/磨牙的区分常在这里
    mel = 2595 * np.log10(1 + f / 700)
    n_mels = 26
    points = np.linspace(mel.min(), mel.max(), n_mels + 2)
    hz = 700 * (10 ** (points / 2595) - 1)
    fb = np.zeros((n_mels, len(f)))
    for i in range(n_mels):
        left, center, right = hz[i], hz[i + 1], hz[i + 2]
        for j, fq in enumerate(f):
            if left <= fq <= center:
                fb[i, j] = (fq - left) / (center - left + 1e-9)
            elif center < fq <= right:
                fb[i, j] = (right - fq) / (right - center + 1e-9)
    mel_spec = np.log1p(fb @ power)
    mfcc = dct(mel_spec, type=2, norm="ortho")[:n_mfcc]
    for i, v in enumerate(mfcc):
        feats[f"mfcc{i:02d}"] = float(v)

    return feats


def build_dataset(dataset, rows):
    X, y, groups, ids = [], [], [], []
    skipped = 0
    excluded = 0
    for r in rows:
        if str(r.get("exclude", "")).lower() == "true":
            excluded += 1
            continue
        lab = r["final_label"]
        if lab not in LABELS:
            skipped += 1
            continue
        path = os.path.join(dataset, "clips", r["file"])
        if not os.path.exists(path):
            skipped += 1
            continue
        f = wav_features(path)
        if f is None:
            skipped += 1
            continue
        X.append(list(f.values()))
        y.append(lab)
        groups.append(r["night"])
        ids.append(r["clip_id"])
    if excluded:
        print(f"排除 {excluded} 条（打标台标记 exclude=true，不参与训练）")
    if skipped:
        print(f"跳过 {skipped} 条（标签非法或文件缺失）")
    return np.array(X), np.array(y), np.array(groups), ids


FEAT_NAMES = ["rms", "rms_cv", "zcr", "centroid", "bandwidth", "flatness",
              "low_ratio", "mid_ratio", "high_ratio"] + [f"mfcc{i:02d}" for i in range(13)]


def report(name, X, y, groups, binary=False):
    if binary:
        y = np.where(y == "grind", "grind", "other")
    labels = ["grind", "other"] if binary else LABELS
    if len(np.unique(y)) < 2:
        print(f"\n[{name}] 只有一个类别，无法评估。")
        return
    clf = RandomForestClassifier(n_estimators=200, random_state=42,
                                 class_weight="balanced", n_jobs=-1)
    cv = GroupKFold(n_splits=min(5, len(np.unique(groups))))
    pred = cross_val_predict(clf, X, y, groups=groups, cv=cv)
    print(f"\n{'=' * 56}")
    print(f"  {name} · 按夜晚分组交叉验证")
    print(f"{'=' * 56}")
    print(classification_report(y, pred, labels=labels, zero_division=0))
    print("混淆矩阵（行=真实，列=预测）：")
    print("       " + "  ".join(f"{l:>7}" for l in labels))
    cm = confusion_matrix(y, pred, labels=labels)
    for lab, row in zip(labels, cm):
        print(f"{lab:>7} " + "  ".join(f"{v:>7}" for v in row))
    print(f"平衡准确率：{balanced_accuracy_score(y, pred):.3f}")
    if not binary:
        clf.fit(X, y)
        imp = sorted(zip(FEAT_NAMES, clf.feature_importances_),
                     key=lambda x: -x[1])[:8]
        print("最重要的 8 个特征：")
        for feat, score in imp:
            print(f"  {feat:>12}  {score:.3f}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dataset", help="导出的数据集目录")
    ap.add_argument("--binary", action="store_true", help="磨牙 vs 其他 二分类")
    args = ap.parse_args()

    rows, src = load_manifest(args.dataset)
    print(f"读取 {len(rows)} 条片段（来源 {os.path.basename(src)}）")
    human = sum(1 for r in rows if r["label_source"] == "human")
    print(f"人工确认：{human} 条（{100 * human / max(len(rows), 1):.1f}%）")
    X, y, groups, _ = build_dataset(args.dataset, rows)
    print(f"可用样本：{len(X)}，特征维度：{X.shape[1]}")
    report("四分类", X, y, groups, binary=False)
    if args.binary:
        report("磨牙 vs 其他", X, y, groups, binary=True)


if __name__ == "__main__":
    main()
