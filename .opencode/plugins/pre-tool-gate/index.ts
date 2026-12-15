// .opencode/plugins/pre-tool-gate/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 工具前置门禁插件：
// 1. bash 命令执行前先过 .harness/scripts/pre_tool.py 危险模式检查
// 2. app/** 文件编辑拦截：只有 coder 子代理、且当前任务处于"计划已批准的在途状态"
//    时才允许编辑业务代码——主会话（build）想直接改代码会被机械拒绝，
//    强制走 planner→plan_gate→coder 的 harness 流程（提示词约束对部分模型不可靠）

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { readFileSync } from "node:fs";
// @ts-ignore - 同上
import { isAbsolute, relative, resolve, sep } from "node:path";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };

const SENTINEL_PATH = ".harness/sessions/sentinel-state.json";
const EDIT_TOOLS = new Set(["edit", "write", "multiedit", "patch"]);

// 从工具参数中提取待写文件路径（edit/write 用 filePath，multiedit 可能带 edits 数组）
function collectEditPaths(args: Record<string, any>): string[] {
    const out: string[] = [];
    const push = (p: unknown) => {
        if (typeof p === "string" && p.trim()) out.push(p.trim());
    };
    push(args?.filePath);
    push(args?.path);
    push(args?.file_path);
    if (Array.isArray(args?.edits)) {
        for (const e of args.edits) push(e?.filePath);
    }
    return out;
}

// 路径是否落在受保护的业务目录 app/** 下（绝对与相对路径均可）
function isUnderApp(p: string): boolean {
    const abs = isAbsolute(p) ? p : resolve(process.cwd(), p);
    const rel = relative(process.cwd(), abs);
    const parts = rel.split(sep);
    return parts[0] === "app" && parts.length > 1;
}

function readSentinel(): Record<string, any> {
    try {
        return JSON.parse(readFileSync(SENTINEL_PATH, "utf-8"));
    } catch {
        return {};
    }
}

async function PreToolGate() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            // ── app/** 编辑拦截 ──────────────────────────────────────────
            if (EDIT_TOOLS.has(input.tool)) {
                const paths = collectEditPaths(output.args ?? {});
                if (paths.some(isUnderApp)) {
                    const r = spawnSync(
                        "python",
                        [".harness/scripts/session_guard.py", input.sessionID],
                        { encoding: "utf-8" },
                    );
                    let identity: { agent?: string; is_main?: boolean | null } = {};
                    try {
                        identity = JSON.parse((r.stdout || "").trim());
                    } catch {
                        // 解析失败按 unknown 处理，走降级判定
                    }

                    if (identity.is_main === true) {
                        throw new Error(
                            "pre-tool-gate: 主会话禁止编辑 app/** 业务代码。" +
                            "请先走 harness 流程：派发 planner 产出需求文档 → plan_gate.py 通过（exit 0）" +
                            "→ 用户确认 → 派发 coder 子代理编码。"
                        );
                    }
                    if (identity.is_main === false && identity.agent !== "coder") {
                        throw new Error(
                            `pre-tool-gate: 只有 coder 子代理可以编辑 app/**，当前会话角色是 ${identity.agent}。`
                        );
                    }
                    // 身份未知（DB 不可读等）→ 降级为状态判定，fail-closed：
                    // 只有"在途且计划已批准"的任务才放行
                    const s = readSentinel();
                    const active = Boolean(s.taskId) && s.planGate === "approved" && s.status !== "completed";
                    if (!active) {
                        throw new Error(
                            "pre-tool-gate: 无法确认会话身份且当前无在途已批准任务，禁止编辑 app/**。" +
                            "请先完成规划门禁（planGate=approved）后再编码。"
                        );
                    }
                    // coder 会话 + 任务在途已批准 → 放行
                    return;
                }
            }

            // ── bash 命令准入 ────────────────────────────────────────────
            // opencode 新版把 bash 工具改名为 shell（2026-12-10 起），两个名字都接受
            if (input.tool !== "bash" && input.tool !== "shell") return;
            const command = output.args?.command;
            if (!command) return;

            const r = spawnSync("python", [".harness/hooks/pre_tool.py", command], { encoding: "utf-8" });
            // 准入引擎无法给出判定时必须 fail-closed，否则门禁会被静默旁路
            if (r.error || (r.status !== 0 && r.status !== 1 && r.status !== 2)) {
                const detail = ((r.error?.message || "") + (r.stderr || "")).trim();
                throw new Error(`pre_tool 准入引擎异常（fail-closed），命令未执行:\n${detail.slice(-2000)}`);
            }
            let out: { decision: string; reasons: string[] };
            try { out = JSON.parse(r.stdout); } catch {
                throw new Error(`pre_tool 输出无法解析（fail-closed），命令未执行:\n${(r.stdout || "").slice(-500)}`);
            }

            if (out.decision === "deny") {
                // 抛错会中断本次工具调用
                throw new Error(`pre_tool 拒绝执行:\n${out.reasons.join("\n")}`);
            }
            if (out.decision === "ask") {
                // ask = 需人工确认。错误信息带回命令哈希与"批准 <hash前8位>"指引；
                // 人工批准经 .harness/scripts/approve_cmd.py 写入 sentinel 白名单后，
                // 同一命令文本在有效期内会被 pre_tool 直接放行（deny 不受影响）
                throw new Error(`pre_tool 要求人工确认:\n${out.reasons.join("\n")}`);
            }
            // allow：放行；若已配置沙箱桥接，命令随后进入 sandbox_run.py
        },
    };
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "pre-tool-gate",
  setup: PreToolGate,
};
