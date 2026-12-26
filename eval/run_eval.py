#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
InterviewReplay 离线评测脚本（B7 eval）

两个维度：
1) 转写错字率 CER：对比人工标注的 reference 与 ASR 原始转写 hypothesis，
   用 Levenshtein 对齐计算 替换(S)/删除(D)/插入(I) 次数，CER = (S+D+I)/len(ref)。
2) 摘要忠实度 groundedness：摘要每条结论的关键证据词是否都能在原文逐字稿中找到，
   缺失即判为「无原文依据（疑似幻觉）」，并与人工标注 expected_grounded 对比准确率。

用法：
    python run_eval.py            # 生成 report.md 并打印摘要
"""

import datetime
import json
import sys
import unicodedata
from collections import Counter
from pathlib import Path

BASE = Path(__file__).resolve().parent
CER_DATASET = BASE / "transcript_cer_dataset.json"
FAITH_DATASET = BASE / "summary_faithfulness_dataset.json"
REPORT_PATH = BASE / "report.md"


def normalize(text: str) -> str:
    """全角转半角、转小写，只保留中英文和数字（去掉空白与标点）。"""
    text = unicodedata.normalize("NFKC", text or "").lower()
    return "".join(ch for ch in text if ch.isalnum())


def align(ref: str, hyp: str):
    """Levenshtein 对齐，返回 (S, D, I, substitutions)。"""
    n, m = len(ref), len(hyp)
    dp = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n + 1):
        dp[i][0] = i
    for j in range(m + 1):
        dp[0][j] = j
    for i in range(1, n + 1):
        for j in range(1, m + 1):
            cost = 0 if ref[i - 1] == hyp[j - 1] else 1
            dp[i][j] = min(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)

    s = d = ins = 0
    subs = []
    i, j = n, m
    while i > 0 or j > 0:
        if i > 0 and j > 0 and dp[i][j] == dp[i - 1][j - 1] + (0 if ref[i - 1] == hyp[j - 1] else 1):
            if ref[i - 1] != hyp[j - 1]:
                s += 1
                subs.append((ref[i - 1], hyp[j - 1]))
            i -= 1
            j -= 1
        elif i > 0 and dp[i][j] == dp[i - 1][j] + 1:
            d += 1
            i -= 1
        else:
            ins += 1
            j -= 1
    subs.reverse()
    return s, d, ins, subs


def evaluate_cer():
    data = json.loads(CER_DATASET.read_text(encoding="utf-8"))
    samples = data["samples"]
    rows = []
    total_ref = total_err = total_s = total_d = total_i = 0
    sub_counter = Counter()
    cat_stats = {}

    for item in samples:
        ref = normalize(item["reference"])
        hyp = normalize(item["hypothesis"])
        s, d, ins, subs = align(ref, hyp)
        err = s + d + ins
        cer = err / len(ref) if ref else 0.0
        total_ref += len(ref)
        total_err += err
        total_s += s
        total_d += d
        total_i += ins
        for pair in subs:
            sub_counter[pair] += 1
        cat = item.get("category", "未分类")
        cs = cat_stats.setdefault(cat, {"count": 0, "ref": 0, "err": 0})
        cs["count"] += 1
        cs["ref"] += len(ref)
        cs["err"] += err
        rows.append({
            "id": item["id"],
            "category": cat,
            "reference": item["reference"],
            "hypothesis": item["hypothesis"],
            "s": s, "d": d, "i": ins, "err": err, "cer": cer,
        })

    overall_cer = total_err / total_ref if total_ref else 0.0
    return {
        "rows": rows,
        "overall_cer": overall_cer,
        "total_ref": total_ref,
        "total_err": total_err,
        "total_s": total_s,
        "total_d": total_d,
        "total_i": total_i,
        "sub_counter": sub_counter,
        "cat_stats": cat_stats,
    }


def evaluate_faithfulness():
    data = json.loads(FAITH_DATASET.read_text(encoding="utf-8"))
    samples = data["samples"]
    rows = []
    correct = 0
    grounded_count = 0

    for item in samples:
        source = normalize(item["source_text"])
        evidence = item.get("evidence", [])
        missing = [ev for ev in evidence if normalize(ev) not in source]
        grounded = len(missing) == 0
        expected = bool(item.get("expected_grounded", True))
        hit = grounded == expected
        correct += 1 if hit else 0
        grounded_count += 1 if grounded else 0
        rows.append({
            "id": item["id"],
            "summary_point": item["summary_point"],
            "missing": missing,
            "grounded": grounded,
            "expected": expected,
            "correct": hit,
        })

    n = len(samples)
    return {
        "rows": rows,
        "total": n,
        "grounded": grounded_count,
        "ungrounded": n - grounded_count,
        "accuracy": correct / n if n else 0.0,
    }


def render_report(cer_res, faith_res):
    lines = []
    now = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    lines.append("# InterviewReplay 评测报告（B7 eval）")
    lines.append("")
    lines.append(f"- 生成时间：{now}")
    lines.append(f"- 转写评测集：{len(cer_res['rows'])} 条标注片段")
    lines.append(f"- 摘要评测集：{faith_res['total']} 条摘要结论")
    lines.append("")

    lines.append("## 一、转写错字率（CER）")
    lines.append("")
    lines.append("> 指标定义：CER = (替换 S + 删除 D + 插入 I) / 参考文本字数（归一化后，忽略标点与空白）。")
    lines.append("")
    lines.append(f"- **整体 CER：{cer_res['overall_cer'] * 100:.2f}%**")
    lines.append(f"- 参考总字数：{cer_res['total_ref']}，错误总数：{cer_res['total_err']}")
    lines.append(f"- 细分：替换 S={cer_res['total_s']}，删除 D={cer_res['total_d']}，插入 I={cer_res['total_i']}")
    lines.append("")
    lines.append("### 分类型统计")
    lines.append("")
    lines.append("| 类型 | 样本数 | 参考字数 | 错误数 | CER |")
    lines.append("| :--- | ---: | ---: | ---: | ---: |")
    for cat, st in sorted(cer_res["cat_stats"].items()):
        cer = st["err"] / st["ref"] if st["ref"] else 0.0
        lines.append(f"| {cat} | {st['count']} | {st['ref']} | {st['err']} | {cer * 100:.2f}% |")
    lines.append("")

    lines.append("### 高频替换对（Top 10）")
    lines.append("")
    lines.append("| 参考字 → 转写字 | 次数 |")
    lines.append("| :--- | ---: |")
    for (r, h), cnt in cer_res["sub_counter"].most_common(10):
        lines.append(f"| {r} → {h} | {cnt} |")
    lines.append("")

    lines.append("### 错字最多的 5 条样本")
    lines.append("")
    lines.append("| 编号 | 类型 | 错误数 | CER | 参考文本 | ASR 原文 |")
    lines.append("| :--- | :--- | ---: | ---: | :--- | :--- |")
    for row in sorted(cer_res["rows"], key=lambda r: r["err"], reverse=True)[:5]:
        lines.append(
            f"| {row['id']} | {row['category']} | {row['err']} | {row['cer'] * 100:.1f}% | "
            f"{row['reference']} | {row['hypothesis']} |"
        )
    lines.append("")

    lines.append("## 二、摘要忠实度（groundedness）")
    lines.append("")
    lines.append("> 判定规则：摘要结论的每个证据关键词都必须出现在原文逐字稿中，缺任意一个即判为「无原文依据（疑似幻觉）」。")
    lines.append("")
    lines.append(f"- 样本数：{faith_res['total']}，有依据：{faith_res['grounded']}，无依据：{faith_res['ungrounded']}")
    lines.append(f"- 无依据占比（幻觉率）：{faith_res['ungrounded'] / faith_res['total'] * 100:.1f}%")
    lines.append(f"- 启发式判定与人工标注一致率：{faith_res['accuracy'] * 100:.1f}%")
    lines.append("")
    lines.append("| 编号 | 判定 | 人工标注 | 是否一致 | 摘要结论 | 缺失证据 |")
    lines.append("| :--- | :--- | :--- | :--- | :--- | :--- |")
    for row in faith_res["rows"]:
        verdict = "有依据" if row["grounded"] else "无依据"
        expected = "有依据" if row["expected"] else "无依据"
        missing = "、".join(row["missing"]) if row["missing"] else "-"
        lines.append(
            f"| {row['id']} | {verdict} | {expected} | {'✓' if row['correct'] else '✗'} | "
            f"{row['summary_point']} | {missing} |"
        )
    lines.append("")
    lines.append("## 三、结论与改进方向")
    lines.append("")
    lines.append(
        f"1. 原始 ASR 转写整体 CER 为 {cer_res['overall_cer'] * 100:.2f}%，错误集中在英文技术术语的同音转写"
        "（如 Redis→瑞迪斯、RocketMQ→若克特MQ、Gateway→关威）以及常见同音字（事务/世务、索引/所引）。"
    )
    lines.append(
        "2. 这类错误恰好是「领域热词表 + LLM 校对」最擅长修复的部分：校对 Prompt 中注入术语表后，"
        "可将 rawText → editedText 的 CER 作为上线前后对比指标持续回归。"
    )
    lines.append(
        f"3. 摘要维度有 {faith_res['ungrounded']} / {faith_res['total']} 条结论在原文中找不到依据，"
        "说明摘要 Prompt 仍存在扩写倾向；后续应在 Prompt 中强约束「只允许复述原文出现过的信息」，"
        "并把该忠实度指标纳入每次 Prompt 变更的回归检查。"
    )
    lines.append("")
    return "\n".join(lines)


def main():
    if not CER_DATASET.exists() or not FAITH_DATASET.exists():
        print("dataset not found", file=sys.stderr)
        return 1
    cer_res = evaluate_cer()
    faith_res = evaluate_faithfulness()
    report = render_report(cer_res, faith_res)
    REPORT_PATH.write_text(report, encoding="utf-8")
    print(f"[CER] samples={len(cer_res['rows'])} overall={cer_res['overall_cer'] * 100:.2f}% "
          f"(S={cer_res['total_s']} D={cer_res['total_d']} I={cer_res['total_i']})")
    print(f"[Faithfulness] samples={faith_res['total']} ungrounded={faith_res['ungrounded']} "
          f"accuracy={faith_res['accuracy'] * 100:.1f}%")
    print(f"report written: {REPORT_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
