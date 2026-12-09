# 训练脚本

从打标台导出的数据集目录出发，提特征 → 训练分类器 → 按夜晚分组交叉验证 → 出评估报告。

## 环境

```bash
python -m venv .venv
.venv/Scripts/activate          # Windows；Linux/Mac 用 source .venv/bin/activate
pip install -r train/requirements.txt
```

不需要 GPU，不需要下载任何预训练模型。

## 跑

```bash
python train/train.py <数据集目录>                  # 四分类
python train/train.py <数据集目录> --binary        # 磨牙 vs 其他（推荐）
python train/train.py <数据集目录> --binary --whole # 回退旧整段特征做对比

# 多个数据集一起训（空格分隔，自动合并，wav 各读各的 clips/）
python train/train.py 数据集A 数据集B --binary --save-model train/models/grind.joblib
```

第二条只做「磨牙 vs 其他」二分类，是抓磨牙场景的主用模式。
多数据集模式适合攒了几晚新标注后回流重训：`GroupKFold` 分组键带上数据集名，
同一数据集内的同一夜不会同时出现在训练和测试集。训完落盘的 `.joblib`
再用 `python train/export_model.py` 导出成 App 可读的 `assets/grind.model`。

## 读哪份清单

优先读打标台导出的 `manifest.labeled.tsv`（含人工标签、`exclude` 列、已删片段过滤）；没有才退回原始 `manifest.tsv`。**标注完先在打标台点「导出标注清单」再训练。**

- `label_source=human` 才是 ground truth；自动标签只兜底。
- `exclude=true` 的片段直接跳过，不参与训练。

## 脚本在做什么

1. 每段 WAV 切成 **1 秒窗**，逐窗提 8 个基础特征（能量、波动、过零率、频谱质心、平坦度、高中低频占比），再对每个特征取 mean/std/max/p25/p75 聚合成 41 维。窗口化是为了避免长片段里几秒磨牙被周围安静段平均掉——实测磨牙召回从 75% 提到 81%。
2. `GroupKFold` 按夜晚分组交叉验证：同一夜的片段不会同时出现在训练和测试集，避免虚高。
3. 随机森林训练，输出 precision / recall / F1、混淆矩阵、平衡准确率、特征重要性。`--whole` 可切回旧的整段 22 维特征做对照。

不需要任何预训练模型基座——单人固定环境、几百段样本，小模型 + 好特征足够。

## 怎么看结果

- **accuracy 会骗人**。磨牙占比低时，全判「其他」也能拿 99%。盯 **grind 那行的 recall**，以及混淆矩阵里 grind 有多少落到 other。
- **precision** 低 = 误报多（翻身、电视判成磨牙）；**recall** 低 = 漏报多（真磨牙没抓到）。自用场景先保 recall，再用人工确认压误报。
- **特征重要性**告诉你模型靠什么判断。`rms_cv_mean`（音量波动）、`mid_ratio`、`low_ratio` 排在前面符合磨牙这种阵发低频摩擦声的听感；如果 `high_ratio` 一家独大但听感是低频，先回听核对标签，别急着调模型。

## 当前数据集实测（2026-12-08）

339 段人工标注（93.9%），排除 20 段、删除 1 段，可用 341 段，按夜分组验证：

| 模式 | 磨牙精确 | 磨牙召回 | 准确率 | 平衡准确率 |
|---|---|---|---|---|
| 磨牙 vs 其他 | 0.81 | 0.81 | 0.87 | 0.853 |
| 四分类 | 0.81 | 0.87 | 0.74 | 0.559 |

四分类里鼾声只有 2 段，不具备统计意义；主用二分类。
