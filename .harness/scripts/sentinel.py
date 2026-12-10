#!/usr/bin/env python3

"""
sentinel.py — sentinel-state.json 的共享读写（跨进程文件锁 + 原子写）

所有需要修改 sentinel 的脚本必须通过 update() 做"锁内读-改-写"，
避免并发丢更新与半写损坏；只读消费方使用 load()。

实现要点:
  - 锁文件 sessions/sentinel.lock：Windows 用 msvcrt.locking，POSIX 用 fcntl.flock
  - 原子写：先写同目录 .tmp，再 os.replace 覆盖（同卷替换，原子生效）
"""

from __future__ import annotations

import copy
import json
import os
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
SENTINEL_PATH = SESSIONS / "sentinel-state.json"
LOCK_PATH = SESSIONS / "sentinel.lock"

DEFAULT_STATE: dict = {
    "taskId": None,
    "planGate": "pending",
    "reviewGate": "pending",
    "testGate": "pending",
    "buildGate": "pending",
    "manualGate": "pending",
    "history": [],
    # pre_tool ask 级人工批准白名单
    "preToolPending": {},
    "preToolApprovals": {},
    # pre_tool deny 熔断计数（同一命令窗口内连续被拒）
    "preToolDenies": {},
    # 任务预算（时长/高风险），gate-fix-loop 入口统一检查，超限停止自动流程
    "budget": {
        "startedAt": None,
        "riskEvents": 0,
    },
}


def _paths() -> tuple[Path, Path]:
    """sentinel 与锁文件路径。测试/隔离场景可用 HARNESS_SENTINEL 覆盖。"""
    env = os.environ.get("HARNESS_SENTINEL")
    if env:
        p = Path(env)
        return p, p.with_name("sentinel.lock")
    return SENTINEL_PATH, LOCK_PATH


def exists() -> bool:
    return _paths()[0].exists()


def load() -> dict:
    """无锁读。仅用于只读消费方；写回必须走 update()。"""
    path, _ = _paths()
    if not path.exists():
        return copy.deepcopy(DEFAULT_STATE)
    return json.loads(path.read_text(encoding="utf-8"))


@contextmanager
def _file_lock():
    _, lock_path = _paths()
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    f = open(lock_path, "a+")
    try:
        if os.name == "nt":
            import msvcrt

            # LK_LOCK：被占用时每秒重试，约 10s 后抛错
            msvcrt.locking(f.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl

            fcntl.flock(f.fileno(), fcntl.LOCK_EX)
        yield
    finally:
        try:
            if os.name == "nt":
                import msvcrt

                f.seek(0)
                msvcrt.locking(f.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                import fcntl

                fcntl.flock(f.fileno(), fcntl.LOCK_UN)
        finally:
            f.close()


def _atomic_write(state: dict) -> None:
    path, _ = _paths()
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(tmp, path)


def update(mutator) -> dict:
    """加锁执行 读 → mutator(state) → 原子写。

    mutator 就地修改传入的 state 并返回它（或返回一个新 dict，返回值必须是 dict）。
    sentinel 文件不存在时从 DEFAULT_STATE 起步。
    """
    with _file_lock():
        state = load()
        result = mutator(state)
        if isinstance(result, dict):
            state = result
        _atomic_write(state)
        return state


def try_update(mutator) -> bool:
    """锁内条件更新（CAS 原语）。

    mutator 返回 dict → 写盘并返回 True；
    mutator 返回 None → 放弃本次修改，不写盘，返回 False。
    用于"仅当条件满足才写入"的场景（如去重时间戳窗口）。
    """
    with _file_lock():
        state = load()
        result = mutator(state)
        if isinstance(result, dict):
            _atomic_write(result)
            return True
        return False
