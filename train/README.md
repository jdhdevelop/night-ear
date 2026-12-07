# 训练脚本

从 App 导出的训练数据集 ZIP 解压目录出发，提特征 → 训练分类器 → 按夜晚分组交叉验证 → 出评估报告。

## 环境

```bash
python -m venv .venv
.venv/Scripts/activate          # Windows；Linux/Mac 用 source .venv/bin/activate
pip install -r train/requirements.txt
```

不需要 GPU，不需要下载任何预训练模型。

## 跑

```bash
python train/train.py <数据集目录>
python train/train.py <数据集目录> --binary
```

第一条跑四分类，第二条只做「磨牙 vs 其他」二分类。

## 脚本在做什么

1. 读 `manifest.tsv`，用 `final_label` 当标签（人工标记优先，自动标签兜底）。
2. 对每段 WAV 提 22 个声学特征：能量/波动、过零率、频谱质心/带宽/平坦度、高中低频占比、13 维 MFCC。全部现场计算，不依赖任何模型基座。
3. 用 `GroupKFold` 按夜晚分组交叉验证——同一夜的片段不会同时出现在训练集和测试集，避免虚高。
4. 随机森林训练，输出 precision / recall / F1、混淆矩阵、平衡准确率、特征重要性。

## 怎么看结果

- **accuracy 会骗人**。磨牙占比很低时，全判成「其他」也能拿 99% 准确率。盯的是 **grind 那一行的 recall**，以及混淆矩阵里 grind 行有多少落到 other 列。
- **precision** 低 = 误报多（把翻身、电视判成磨牙）；**recall** 低 = 漏报多（真磨牙没抓到）。自用场景通常先保 recall，再用人工确认压误报。
- **特征重要性**告诉你模型靠什么判断。如果 `high_ratio` 排在前面但你听感的磨牙是低频声，说明标签和特征对不上——回听核对，别急着调模型。

## 人工标记为什么关键

`label_source` 列区分人工和自动标签。模型自己打的标签不算 ground truth，只有你回听确认过的才算。当前数据集人工标记很少时，报告里的磨牙 recall 为 0 是正常现象——不是模型不行，是没有可学的样本。先补全人工标记再跑，数字才有意义。
