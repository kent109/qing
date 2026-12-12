#!/usr/bin/env python3

"""
verify_agents.py — 角色注册生效验证

启动临时 opencode serve，查询 agent API，逐角色核对注册状态并打印日志：
  - 角色 ∈ {planner, coder, reviewer, verifier} 已注册
  - mode == subagent
  - permissions 非空（权限边界已挂载）
退出码: 0=全部生效, 1=任一角色缺失或异常, 2=环境错误（serve 启动失败）

日志: .harness/logs/verify_agents.log（logs 不入库）
"""

from __future__ import annotations

import base64
import json
import re
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOG_DIR = ROOT / ".harness/logs"
ROLES = ("planner", "coder", "reviewer", "verifier")
PORT = 4173  # 避开常用端口；脚本独占，跑完即杀


def now() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def api_get(url: str, password: str, timeout: float = 15.0):
    token = base64.b64encode(f"opencode:{password}".encode()).decode()
    req = urllib.request.Request(url, headers={"Authorization": f"Basic {token}"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main() -> int:
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    lines: list[str] = [f"# verify_agents @ {now()}"]

    # 1. 启动临时 serve（Windows 上 opencode 是 .ps1，须走 shell 解析）
    proc = subprocess.Popen(
        ["opencode", "serve", "--port", str(PORT)],
        cwd=str(ROOT),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True, encoding="utf-8", errors="replace",
        shell=True,
    )
    password = None
    deadline = time.time() + 40
    while time.time() < deadline:
        line = proc.stdout.readline() if proc.stdout else ""
        if not line and proc.poll() is not None:
            break
        m = re.search(r"server password (\S+)", line or "")
        if m:
            password = m.group(1)
            break
    if not password:
        lines.append("[FAIL] 40s 内未读到 serve 密码，环境错误")
        (LOG_DIR / "verify_agents.log").write_text("\n".join(lines) + "\n", encoding="utf-8")
        proc.kill()
        print("\n".join(lines))
        return 2
    lines.append(f"[OK] serve 已启动 port={PORT}")

    # 2. 预热：GET /api/config 触发项目加载（agent 列表是懒填充的），随后轮询等待
    loc = "location[directory]=" + str(ROOT)
    deadline = time.time() + 25
    agents: dict = {}
    while time.time() < deadline:
        try:
            api_get(f"http://127.0.0.1:{PORT}/api/config", password)
            data = api_get(f"http://127.0.0.1:{PORT}/api/agent?{loc}", password)
            agents = {a.get("name"): a for a in data.get("data", [])}
            if all(r in agents for r in ROLES):
                break
        except (urllib.error.URLError, json.JSONDecodeError):
            pass
        time.sleep(2)
    lines.append(f"[OK] API 返回 {len(agents)} 个 agent: {', '.join(sorted(agents))}")

    # 3. 逐角色核对（API 不回 prompt 字段，用 description 的注册壳标记代替）
    all_ok = True
    for role in ROLES:
        agent = agents.get(role)
        if agent is None:
            lines.append(f"[FAIL] {role}: 未注册")
            all_ok = False
            continue
        mode = agent.get("mode")
        perm_count = len(agent.get("permissions") or [])
        is_shell = "契约唯一事实来源" in (agent.get("description") or "")
        if mode != "subagent" or perm_count == 0 or not is_shell:
            lines.append(
                f"[FAIL] {role}: mode={mode} permissions={perm_count} 注册壳标记={is_shell}"
            )
            all_ok = False
        else:
            lines.append(
                f"[PASS] {role}: mode=subagent, permissions={perm_count} 条, "
                f"注册壳描述 ✓（行为规范指向 .harness/agents/{role}.md）"
            )

    # 4. 清理 serve 进程树
    subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], capture_output=True)
    lines.append("[OK] 临时 serve 已清理")

    verdict = "全部角色生效" if all_ok else "存在未生效角色"
    lines.append(f"== 结论: {verdict} ==")
    (LOG_DIR / "verify_agents.log").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
