#!/usr/bin/env python3

"""
post_edit.py — 编辑后度量门禁

由 .opencode/plugins/metrics-gate/index.ts 在 edit/write 后调用。
读取 code_spec.md 配套的 code_metrics.json，对目标文件做 AST 度量。
违规 → exit 1，插件抛出错误，编辑被阻断。
"""

import ast, json, sys
from pathlib import Path

CONFIG_PATH = Path(".harness/configs/code_metrics.json")
CFG = json.loads(CONFIG_PATH.read_text())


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
