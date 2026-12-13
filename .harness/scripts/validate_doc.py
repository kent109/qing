#!/usr/bin/env python3
"""
validate_doc.py — 需求/修复文档的结构与可执行性门禁

在 Harness 流程中的位置:
    planner 产出 .harness/deliverables/features/*.md 或 bugfixes/*.md
        -> post_task hook 调用本脚本
        -> exit 0 才允许进入"计划门禁"状态转换与 coding 阶段

用法:
    python validate_doc.py <doc_path>
    python validate_doc.py --dir .harness/deliverables/features
    python validate_doc.py <doc_path> --strict --config .harness/configs/doc_rules.json

退出码:
    0  通过（或仅有 warn 且未开启 --strict）
    1  存在 block 级问题
    2  --strict 模式下存在 warn 级问题
"""

from __future__ import annotations

import argparse
import copy
import json
import re
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path
from typing import Optional

BLOCK, WARN, INFO = "BLOCK", "WARN", "INFO"

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]

# ---------------------------------------------------------------------------
# 默认规则（可被 --config 指定的 JSON 覆盖）
# ---------------------------------------------------------------------------
DEFAULT_RULES = {
    "feature": {
        "namingPattern": r"^FEAT-\d{8}-\d{2}-[a-z0-9]+(?:-[a-z0-9]+)*\.md$",
        "requiredSections": [
            "背景与目标",
            "范围",
            "验收标准",
            "假设清单",
            "风险与回滚方案",
        ],
        "acceptance": {"minCount": 1},
    },
    "bugfix": {
        "namingPattern": r"^BUG-\d{8}-\d{2}-[a-z0-9]+(?:-[a-z0-9]+)*\.md$",
        "requiredSections": [
            "问题现象",
            "根因分析",
            "修复方案",
            "验收标准",
            "回归风险",
        ],
        "acceptance": {"minCount": 1},
    },
    # lite 轻量模板：文档首部含 "mode: lite" 标记行时生效（小任务快速通道）
    "featureLite": ["目标", "范围", "验收标准"],
    "bugfixLite": ["问题现象", "修复方案", "验收标准"],
    "vagueWords": [
        "应该",
        "大概",
        "可能",
        "差不多",
        "功能正常",
        "没问题",
        "酌情",
        "适当",
    ],
    # 验收标准中"可执行"的粗筛标记：命中任一即视为可执行
    "executableMarkers": [
        r"`[^`]+`",  # 反引号内命令/字段
        r"\b(pytest|curl|npm|pnpm|yarn|python|bash|grep|SELECT|INSERT|UPDATE|DELETE)\b",
        r"\b(GET|POST|PUT|DELETE|PATCH)\s+/",  # HTTP 方法 + 路径
        r"(==|!=|>=|<=|>|<)\s*\d+",  # 数值比较
        # 中文关键词不能用 \b 边界：中文两侧同为 \w，边界永不成立
        r"(返回|等于|匹配|包含|不超过|至少|至多|\bexit\s+code\b|断言)",
    ],
}


# ---------------------------------------------------------------------------
# Markdown 解析
# ---------------------------------------------------------------------------
def parse_sections(text: str) -> dict[str, str]:
    """按二级标题 (## ) 切分 Markdown，返回 {原始章节名: 内容}。"""
    sections: dict[str, str] = {}
    current: Optional[str] = None
    buf: list[str] = []
    for line in text.splitlines():
        m = re.match(r"^##\s+(.+?)\s*$", line)
        if m:
            if current is not None:
                sections[current] = "\n".join(buf).strip()
            current = m.group(1).strip()
            buf = []
        else:
            buf.append(line)
    if current is not None:
        sections[current] = "\n".join(buf).strip()
    return sections


def normalize_heading(h: str) -> str:
    """去掉前导编号与括号注释，例如 '1. 验收标准（可执行）' -> '验收标准'。"""
    h = re.sub(r"^[\d.\s、]+", "", h)
    h = re.sub(r"[（(].*?[）)]", "", h).strip()
    return h


def extract_list_items(content: str) -> list[str]:
    """提取章节内的有序/无序列表项。"""
    items = []
    for line in content.splitlines():
        m = re.match(r"^\s*(?:[-*+]|\d+\.)\s+(.+)$", line)
        if m:
            items.append(m.group(1).strip())
    return items


def extract_clarify_block(text: str) -> Optional[dict]:
    """提取 ```json clarify-request ... ``` 块。"""
    m = re.search(r"```json\s+clarify-request\s*\n(.*?)```", text, re.DOTALL)
    if not m:
        return None
    try:
        return json.loads(m.group(1))
    except json.JSONDecodeError as e:
        raise ValueError(f"clarify-request JSON 块解析失败: {e}") from e


# ---------------------------------------------------------------------------
# 范围提取（供 review_gate.py 的 SCOPE-OUT-OF-BOUNDS 检查消费）
# ---------------------------------------------------------------------------
def find_scope_content(text: str) -> Optional[str]:
    """定位"范围"章节内容（标题常合并写作"范围 / 非目标"）；
    bugfix 文档无范围章节时回退到修复方案。"""
    normalized = {normalize_heading(k): v for k, v in parse_sections(text).items()}
    for name, body in normalized.items():
        if "范围" in name:
            return body
    for name, body in normalized.items():
        if "修复方案" in name or "实现方案" in name:
            return body
    return None


def extract_scope_roots(text: str) -> list[str]:
    """从范围章节提取路径前缀。只认含 "/" 的路径形 token，跳过"非目标"行，
    去掉 glob 尾部（app/backend/** -> app/backend），供 review_gate 前缀匹配。"""
    content = find_scope_content(text)
    if not content:
        return []
    lines = [l for l in content.splitlines() if "非目标" not in l]
    scope = "\n".join(lines)
    tokens = set(re.findall(r"`([^`]+)`", scope))
    tokens.update(re.findall(r"(?:^|[\s('\"\[])((?:[\w.-]+/)+[\w*.-]+)", scope))
    roots: list[str] = []
    for t in sorted(tokens):
        if "://" in t:
            continue
        t = re.sub(r"(/\*)+$", "", t).rstrip("*").rstrip("/")
        if "/" in t and t not in roots:
            roots.append(t)
    return roots


def record_scope_roots(path: Path) -> list[str]:
    """文档通过校验后，将范围声明写入 sentinel，供 review_gate 越界检查消费。"""
    roots = extract_scope_roots(path.read_text(encoding="utf-8"))

    def _apply(state: dict) -> None:
        # 新任务起点：taskId 变化时重置全部任务级门禁。
        # 上一单终态（review/test/build=passed）若不重置，post_task 的四态校验
        # 会被遗留值欺骗，新任务的门禁全部被跳过。
        if state.get("taskId") != path.stem:
            for gate in ("reviewGate", "testGate", "buildGate", "manualGate"):
                state[gate] = "pending"
        state["taskId"] = path.stem
        state["docPath"] = str(path).replace("\\", "/")
        state["scopeRoots"] = roots

    update_sentinel(_apply)
    return roots


# ---------------------------------------------------------------------------
# 判定函数
# ---------------------------------------------------------------------------
def is_executable(item: str, markers: list[str]) -> bool:
    return any(re.search(p, item, re.IGNORECASE) for p in markers)


def find_vague_words(item: str, words: list[str]) -> list[str]:
    return [w for w in words if w in item]


def check_document(
    path: Path, doc_type: str, rules: dict
) -> tuple[list[str], list[str]]:
    """返回 (blocks, warns)。"""
    blocks: list[str] = []
    warns: list[str] = []
    type_rules = rules[doc_type]
    text = path.read_text(encoding="utf-8")

    # 1. 命名规范
    if not re.match(type_rules["namingPattern"], path.name):
        blocks.append(
            f"命名不符合规范: {path.name}（期望如 FEAT-20261203-01-sales-report.md，NN 为两位序号）"
        )

    # 1.1 taskId 唯一性：同前缀+日期+序号的文档不允许重复（deliverables 与 _archive 均查）。
    # NN 序号由 planner 按当日同前缀已有最大序号 +1 分配（隔日从 01 重新计数），此处做硬性冲突拦截。
    if re.match(type_rules["namingPattern"], path.name):
        prefix = path.stem.split("-")[0]
        for search_dir in (ROOT / ".harness/deliverables", ROOT / ".harness/_archive"):
            if not search_dir.is_dir():
                continue
            for existing in search_dir.rglob(f"{prefix}-*.md"):
                if existing.name == path.name and existing.resolve() != path.resolve():
                    blocks.append(
                        f"taskId 冲突: {path.name} 已存在于 {existing.parent}，"
                        f"NN 序号应取当日同前缀（{prefix}-）已有最大序号 +1"
                    )
                    break

    sections = parse_sections(text)
    normalized = {normalize_heading(k): v for k, v in sections.items()}

    # 2. 必填章节（lite 模式按轻量清单校验，标记行只认文档前 12 行）
    lite = bool(
        re.search(
            r"^mode:\s*lite\s*$", "\n".join(text.splitlines()[:12]), re.M
        )
    )
    required = (
        rules.get(f"{doc_type}Lite", type_rules["requiredSections"])
        if lite
        else type_rules["requiredSections"]
    )
    if lite:
        pass  # lite 状态提示由 main() 以 INFO 级别输出，不作为 warn（strict 不应因标记行本身失败）
    for req in required:
        if not any(req in k for k in normalized):
            blocks.append(f"缺失必填章节: {req}")

    # 3. 验收标准
    acc_key = next((k for k in normalized if "验收标准" in k), None)
    if acc_key is None:
        blocks.append("缺失验收标准章节")
    else:
        items = extract_list_items(normalized[acc_key])
        min_count = type_rules["acceptance"]["minCount"]
        if len(items) < min_count:
            blocks.append(f"验收标准条目不足: {len(items)} < {min_count}")
        for i, item in enumerate(items, 1):
            if not is_executable(item, rules["executableMarkers"]):
                blocks.append(
                    f"验收标准第 {i} 条不可执行（缺少命令/断言/比较）: {item[:60]}"
                )
            vague = find_vague_words(item, rules["vagueWords"])
            if vague:
                warns.append(f"验收标准第 {i} 条含模糊词 {vague}: {item[:60]}")

    # 4. 假设标记闭环
    if "[假设]" in text or "【假设】" in text:
        if not any("假设清单" in k for k in normalized):
            blocks.append("正文含 [假设] 标记，但缺少「假设清单」章节汇总")

    # 5. clarify-request 状态
    try:
        clarify = extract_clarify_block(text)
    except ValueError as e:
        blocks.append(str(e))
        clarify = None
    if clarify is None:
        warns.append("未找到 clarify-request 块（若需求本身充分、无未决问题，可忽略）")
    else:
        questions = {q.get("id"): q for q in clarify.get("questions", [])}
        unanswered = [
            qid
            for qid in (clarify.get("blockedUntilAnswered") or [])
            if not (questions.get(qid) or {}).get("answered")
        ]
        if unanswered:
            blocks.append(f"阻塞性问题未回答: {unanswered}")
        if clarify.get("status") == "pending":
            blocks.append("clarify-request 状态仍为 pending，说明澄清阶段未关闭")
        if clarify.get("understandingConfirmed") is False:
            warns.append(
                "clarify-request 中 understandingConfirmed=false，用户尚未确认需求理解"
            )

    return blocks, warns


# ---------------------------------------------------------------------------
# 配置与主流程
# ---------------------------------------------------------------------------
def load_rules(config_path: Optional[Path]) -> dict:
    rules = copy.deepcopy(DEFAULT_RULES)
    if config_path and config_path.exists():
        override = json.loads(config_path.read_text(encoding="utf-8"))
        for k, v in override.items():
            if isinstance(v, dict) and isinstance(rules.get(k), dict):
                rules[k].update(v)
            else:
                rules[k] = v
    return rules


def infer_type(path: Path) -> str:
    return "bugfix" if path.name.startswith("BUG-") else "feature"


def collect_targets(args) -> list[Path]:
    if args.dir:
        return sorted(
            p for p in Path(args.dir).glob("*.md") if p.name.lower() != "readme.md"
        )
    return [Path(args.doc_path)]


def main() -> int:
    parser = argparse.ArgumentParser(description="需求/修复文档门禁")
    parser.add_argument("doc_path", nargs="?", help="单个文档路径")
    parser.add_argument("--dir", help="批量校验目录下所有 .md")
    parser.add_argument(
        "--type", choices=["feature", "bugfix"], help="文档类型；缺省按文件名推断"
    )
    parser.add_argument("--config", help="规则 JSON 路径")
    parser.add_argument("--strict", action="store_true", help="warn 也视为失败")
    args = parser.parse_args()

    if not args.doc_path and not args.dir:
        parser.error("必须提供 doc_path 或 --dir")

    rules = load_rules(Path(args.config) if args.config else None)
    targets = collect_targets(args)
    if not targets:
        print(f"[{WARN}] 目录下无待校验文档: {args.dir}")
        return 0 if not args.strict else 2

    total_blocks = total_warns = 0
    for path in targets:
        if not path.exists():
            print(f"[{BLOCK}] 文件不存在: {path}")
            total_blocks += 1
            continue
        doc_type = args.type or infer_type(path)
        head = path.read_text(encoding="utf-8", errors="replace").splitlines()[:12]
        if any(re.match(r"^mode:\s*lite\s*$", ln) for ln in head):
            print(f"  [{INFO}] lite 模式：必填章节按轻量清单校验")
        blocks, warns = check_document(path, doc_type, rules)
        print(f"\n[{INFO}] 校验 {path}  (type={doc_type})")
        for b in blocks:
            print(f"  [{BLOCK}] {b}")
        for w in warns:
            print(f"  [{WARN}]  {w}")
        if not blocks:
            # 单文档校验且通过时，把范围声明写入 sentinel（供 review_gate 越界检查）
            roots = record_scope_roots(path)
            if roots:
                print(f"  [ OK ] scopeRoots 已写入 sentinel: {roots}")
            else:
                warns.append("范围章节未提取到任何路径声明，review_gate 将跳过越界检查")
                print(f"  [{WARN}] 范围章节未提取到路径声明，scopeRoots 为空")
        if not blocks and not warns:
            print("  [ OK ] 全部通过")
        total_blocks += len(blocks)
        total_warns += len(warns)

    print(f"\n汇总: {total_blocks} block, {total_warns} warn")
    if total_blocks:
        print("结果: FAILED")
        return 1
    if total_warns and args.strict:
        print("结果: FAILED (strict)")
        return 2
    print("结果: PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
