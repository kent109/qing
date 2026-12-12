#!/usr/bin/env python3

"""
post_edit.py — 编辑后度量门禁

由 .opencode/plugins/metrics-gate/index.ts 在 edit/write 后调用。
读取 CODE_SPEC.md 配套的 code_metrics.json，对目标文件做度量：
- Python: ast 精确度量
- Java / TS/JS: 签名正则 + 花括号深度配对的块扫描（零依赖，度量用途的近似）
违规 → exit 1，插件抛出错误，编辑被阻断。
"""

import ast, json, re, sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

CONFIG_PATH = Path(".harness/configs/code_metrics.json")
CFG = json.loads(CONFIG_PATH.read_text())

TS_SUFFIXES = {".ts", ".tsx", ".js", ".jsx", ".mjs"}


def effective_loc(node: ast.AST) -> int:
    """统计有效行：排除空行与纯注释行。"""
    lines = Path(node.__dict__.get("_filepath", "")).read_text().splitlines()
    start, end = node.lineno - 1, node.end_lineno
    return sum(
        1 for l in lines[start:end] if l.strip() and not l.strip().startswith("#")
    )


def count_forwarding_methods(cls: ast.ClassDef) -> tuple[int, int]:
    methods = [
        n for n in cls.body if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef))
    ]
    forward = 0
    for m in methods:
        body = [
            s
            for s in m.body
            if not isinstance(s, ast.Expr) or not isinstance(s.value, ast.Constant)
        ]
        if (
            len(body) == 1
            and isinstance(body[0], ast.Return)
            and isinstance(body[0].value, ast.Call)
        ):
            call = body[0].value
            if (
                isinstance(call.func, ast.Attribute)
                and isinstance(call.func.value, ast.Name)
                and call.func.value.id == "self"
            ):
                forward += 1
    return forward, len(methods)


def cyclomatic_complexity(node: ast.AST) -> int:
    """粗粒度圈复杂度：分支/循环/异常/布尔运算 +1。"""
    count = 1
    for child in ast.walk(node):
        if isinstance(
            child,
            (
                ast.If,
                ast.For,
                ast.While,
                ast.ExceptHandler,
                ast.With,
                ast.Assert,
                ast.IfExp,
            ),
        ):
            count += 1
        elif isinstance(child, ast.BoolOp):
            count += len(child.values) - 1
    return count


def check_file(path: Path) -> list[str]:
    suffix = path.suffix.lower()
    if suffix == ".py":
        return check_python(path)
    if suffix == ".java":
        return check_block_lang(path, "java")
    if suffix in TS_SUFFIXES:
        return check_block_lang(path, "ts")
    return []


def check_python(path: Path) -> list[str]:
    if path.suffix != ".py":
        return []
    try:
        tree = ast.parse(path.read_text())
    except SyntaxError as e:
        return [f"SYNTAX_ERROR {path}: {e}"]

    violations = []
    top_units = 0
    for node in ast.walk(tree):
        if isinstance(node, ast.ClassDef):
            node.__dict__["_filepath"] = str(path)
            methods = [
                n
                for n in node.body
                if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef))
            ]
            if len(methods) > CFG["max_class_methods"]:
                violations.append(
                    f"CLASS_METHODS {path}:{node.lineno} {node.name} has {len(methods)} > {CFG['max_class_methods']}"
                )
            if effective_loc(node) > CFG["max_class_effective_loc"]:
                violations.append(
                    f"CLASS_LOC {path}:{node.lineno} {node.name} effective LOC > {CFG['max_class_effective_loc']}"
                )
            fwd, total = count_forwarding_methods(node)
            if total and fwd / total > CFG["forwarding_method_ratio_block"]:
                violations.append(
                    f"FORWARDING_CLASS {path}:{node.lineno} {node.name} forwarding ratio {fwd}/{total} > {CFG['forwarding_method_ratio_block']}"
                )

        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            node.__dict__["_filepath"] = str(path)
            if effective_loc(node) > CFG["max_function_loc"]:
                violations.append(
                    f"FUNCTION_LOC {path}:{node.lineno} {node.name} > {CFG['max_function_loc']} lines"
                )
            cc = cyclomatic_complexity(node)
            if cc > CFG["max_cyclomatic_complexity"]:
                violations.append(
                    f"CYCLOMATIC {path}:{node.lineno} {node.name} CC={cc} > {CFG['max_cyclomatic_complexity']}"
                )

    for node in tree.body:
        if isinstance(node, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
            top_units += 1
    if top_units > CFG["max_top_level_units_per_file"]:
        violations.append(
            f"FILE_UNITS {path}: {top_units} top-level units > {CFG['max_top_level_units_per_file']}"
        )

    return violations


# ---- Java / TS 块扫描度量（零依赖近似） ----

JAVA_CLASS_RE = re.compile(
    r"^\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed)\s+)*"
    r"(?:class|interface|enum|record)\s+(\w+)"
)
JAVA_METHOD_RE = re.compile(
    r"^\s*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default)\s+)*"
    r"(?:<[^>]+>\s+)?(?:(?:[\w.$<>\[\], ?]+\s+))?(\w+)\s*\([^)]*\)\s*"
    r"(?:throws\s+[\w.$,\s]+)?\{"
)
JAVA_CC_RE = re.compile(r"\b(if|for|while|case|catch)\b|&&|\|\||\?(?![.\w])")
JAVA_CONTROL_WORDS = {
    "if", "else", "for", "while", "do", "switch", "case", "catch", "try",
    "finally", "return", "throw", "new", "synchronized",
}

TS_CLASS_RE = re.compile(r"^\s*(?:export\s+)?(?:default\s+)?(?:abstract\s+)?class\s+(\w+)")
TS_FUNC_RE = re.compile(
    r"^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?function\s*\*?\s*(\w+)"
)
TS_METHOD_RE = re.compile(
    r"^\s*(?:(?:public|private|protected|static|readonly|async|get|set|export|default)\s+)*"
    r"(\w+)\s*\([^)]*\)\s*(?::\s*[^{;=]+)?\{\s*$"
)
TS_CONST_FN_RE = re.compile(
    r"^\s*(?:export\s+)?(?:const|let|var)\s+(\w+)\s*(?::[^=]+)?=\s*"
    r"(?:async\s*)?(?:function\b|\([^)]*\)\s*(?::[^=]+)?=>)"
)
TS_CC_RE = re.compile(r"\b(if|for|while|case|catch)\b|&&|\|\||\?(?![.?])")
TS_CONTROL_WORDS = JAVA_CONTROL_WORDS

FORWARDING_RE = re.compile(r"^(?:return\s+)?this\.\w+\s*\(")


def _is_effective(line: str) -> bool:
    """有效行：非空行且不是纯注释行。"""
    s = line.strip()
    if not s or s.startswith(("#", "//", "/*", "*")):
        return False
    return True


def _block_end(lines: list[str], start: int) -> int | None:
    """从第 start 行(0-based)找第一个 { 的配对 }，返回其所在行(含)。"""
    depth = 0
    opened = False
    for j in range(start, len(lines)):
        for ch in lines[j]:
            if ch == "{":
                depth += 1
                opened = True
            elif ch == "}":
                depth -= 1
                if opened and depth == 0:
                    return j
    return None


def _effective_loc(lines: list[str], start: int, end: int) -> int:
    return sum(1 for l in lines[start : end + 1] if _is_effective(l))


def _method_headers(lines: list[str], header_re, control_words, ends_with_brace=True):
    """返回 [(line_idx, name)]；跳过注释行、以 } 开头的行和控制流关键字。"""
    out = []
    for i, line in enumerate(lines):
        s = line.strip()
        if not _is_effective(line) or s.startswith("}"):
            continue
        m = header_re.match(line)
        if not m:
            continue
        name = m.group(1)
        if name in control_words:
            continue
        if ends_with_brace and not s.endswith("{"):
            continue
        out.append((i, name))
    return out


def _forwarding_ratio(lines: list[str], methods: list[tuple[int, int]], block_end: int):
    """转发方法：方法体有效语句仅一行且为 return this.xxx(...)。
    单行方法（{ return ...; }）从行内花括号间取体。"""
    fwd = 0
    for start, _name in methods:
        end = min(block_end, _block_end(lines, start) or block_end)
        if end == start:
            line = lines[start]
            inner = line[line.find("{") + 1 : line.rfind("}")].strip()
            body = [inner] if inner else []
        else:
            body = [l.strip() for l in lines[start + 1 : end] if _is_effective(l)]
        if len(body) == 1 and FORWARDING_RE.match(body[0]):
            fwd += 1
    return fwd


def check_block_lang(path: Path, lang: str) -> list[str]:
    text = path.read_text(encoding="utf-8", errors="replace")
    lines = text.splitlines()
    violations = []

    if lang == "java":
        class_re, func_res, cc_re, ctrl = (
            JAVA_CLASS_RE, [JAVA_METHOD_RE], JAVA_CC_RE, JAVA_CONTROL_WORDS,
        )
        ends_brace = False
    else:
        class_re, func_res, cc_re, ctrl = (
            TS_CLASS_RE, [TS_FUNC_RE, TS_METHOD_RE, TS_CONST_FN_RE], TS_CC_RE,
            TS_CONTROL_WORDS,
        )
        ends_brace = True

    # 顶层单元数：列 0 起始的 class/function 头
    top_units = 0
    for i, line in enumerate(lines):
        if not line or line[0].isspace():
            continue
        if class_re.match(line) or any(r.match(line) for r in func_res):
            top_units += 1
    if top_units > CFG["max_top_level_units_per_file"]:
        violations.append(
            f"FILE_UNITS {path}: {top_units} top-level units"
            f" > {CFG['max_top_level_units_per_file']}"
        )

    # 类度量
    for i, name in _method_headers(lines, class_re, ctrl, ends_with_brace=False):
        end = _block_end(lines, i)
        if end is None:
            violations.append(f"BRACE_IMBALANCE {path}:{i + 1} class {name} 块未闭合")
            continue
        loc = _effective_loc(lines, i, end)
        if loc > CFG["max_class_effective_loc"]:
            violations.append(
                f"CLASS_LOC {path}:{i + 1} {name} effective LOC > {CFG['max_class_effective_loc']}"
            )
        methods = []
        for fr in func_res:
            methods.extend(_method_headers(lines[i + 1 : end + 1], fr, ctrl, ends_brace))
        # 类内方法行号映射回全文件
        methods = [(i + 1 + idx, n) for idx, n in methods]
        if len(methods) > CFG["max_class_methods"]:
            violations.append(
                f"CLASS_METHODS {path}:{i + 1} {name} has {len(methods)}"
                f" > {CFG['max_class_methods']}"
            )
        fwd = _forwarding_ratio(lines, methods, end)
        if methods and fwd / len(methods) > CFG["forwarding_method_ratio_block"]:
            violations.append(
                f"FORWARDING_CLASS {path}:{i + 1} {name} forwarding ratio"
                f" {fwd}/{len(methods)} > {CFG['forwarding_method_ratio_block']}"
            )

    # 函数度量（全量：顶层函数与类内方法统一适用 FUNCTION_LOC/CYCLOMATIC）
    all_methods = []
    for fr in func_res:
        all_methods.extend(_method_headers(lines, fr, ctrl, ends_brace))
    for start, name in all_methods:
        end = _block_end(lines, start)
        if end is None:
            violations.append(
                f"BRACE_IMBALANCE {path}:{start + 1} function {name} 块未闭合"
            )
            continue
        loc = _effective_loc(lines, start, end)
        if loc > CFG["max_function_loc"]:
            violations.append(
                f"FUNCTION_LOC {path}:{start + 1} {name} > {CFG['max_function_loc']} lines"
            )
        block_text = "\n".join(lines[start : end + 1])
        cc = 1 + len(cc_re.findall(block_text))
        if cc > CFG["max_cyclomatic_complexity"]:
            violations.append(
                f"CYCLOMATIC {path}:{start + 1} {name} CC={cc}"
                f" > {CFG['max_cyclomatic_complexity']}"
            )

    return violations


def main() -> int:
    if len(sys.argv) < 2:
        return 0
    all_v = []
    for arg in sys.argv[1:]:
        p = Path(arg)
        if p.exists() and p.is_file():
            all_v.extend(check_file(p))
    if all_v:
        print("\n".join(all_v))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
