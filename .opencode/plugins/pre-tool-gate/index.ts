// .opencode/plugins/pre-tool-gate/index.ts

// OpenCode 2.x 插件 API：钩子必须在 setup(ctx) 内经 ctx.tool.hook 注册。
// V1 的"setup 返回钩子表"在 V2 中被静默忽略（官方迁移指南：V1 implementations
// do not run in V2）——2026-12-16 排障确认，此前所有钩子从未生效。
// V2 回调收到单个 mutable event（event.tool / event.input），throw 即阻断。

// 工具前置门禁插件：
// 1. bash/shell 命令执行前先过 .harness/scripts/pre_tool.py 危险模式检查
// 2. app/** 文件编辑拦截：只有 coder 子代理、且当前任务处于"计划已批准的在途状态"
//    时才允许编辑业务代码——主会话（build）想直接改代码会被机械拒绝

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { existsSync, readFileSync } from "node:fs";
// @ts-ignore - 同上
import { isAbsolute, relative, resolve, sep, join } from "node:path";

type ToolEvent = { tool?: string; sessionID?: string; callID?: string; input?: Record<string, any> };

// 插件 server 进程的 cwd 不一定是项目根（实测可能是用户主目录），
// 一律以 ctx.location.directory（插件加载位置）为基准
let ROOT = process.cwd();
const SENTINEL_REL = ".harness/sessions/sentinel-state.json";
const QUICK_FLAG_REL = ".harness/sessions/quick-mode.flag";
const EDIT_TOOLS = new Set(["edit", "write", "multiedit", "patch"]);

// quick 模式（用户确认后由 quick_mode.py --on --confirm 写入 flag）：主会话可直接改 app/**
function quickModeActive(): boolean {
    try {
        return existsSync(join(ROOT, QUICK_FLAG_REL));
    } catch {
        return false;
    }
}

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
    const abs = isAbsolute(p) ? p : resolve(ROOT, p);
    const rel = relative(ROOT, abs);
    const parts = rel.split(sep);
    return parts[0] === "app" && parts.length > 1;
}

// harness 框架自身保护：.harness/** 对所有 agent 一律禁写
//（含 coder 子代理；quick 模式也不放行）。门禁维护只在用户确认后的维护会话进行，
// 模型遇拦截应上报用户，禁止自行修改门禁。
// 窄口（harness 流程自身的环节）：
// 1. .harness/deliverables/**（需求文档）——planner 回写文档并重跑 plan_gate；
// 2. .harness/sessions/ 下两个流程产物——review-semantic.json 供 reviewer 落盘
//    语义审查结论（finalize 门禁依赖）、lessons_draft.md 供主会话写教训草稿。
//    sentinel-state.json / quick-mode.flag 等门禁状态文件仍禁（禁止手动改门禁状态）。
const SESSIONS_WRITABLE = new Set(["review-semantic.json", "lessons_draft.md"]);

function isUnderHarness(p: string): boolean {
    const abs = isAbsolute(p) ? p : resolve(ROOT, p);
    const rel = relative(ROOT, abs);
    const parts = rel.split(sep);
    const top = parts[0];
    if (top !== ".harness" && top !== ".claude") return false;
    if (parts.length < 2) return true;
    if (parts[1] === "deliverables") return false;
    if (parts[1] === "sessions" && SESSIONS_WRITABLE.has(parts[2] ?? "")) return false;
    return true;
}

function readSentinel(): Record<string, any> {
    try {
        return JSON.parse(readFileSync(join(ROOT, SENTINEL_REL), "utf-8"));
    } catch {
        return {};
    }
}

export default {
    id: "pre-tool-gate",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());

        // ── 权限评估层拦截（探针实证该钩子对 edit/shell/glob/grep 均触发）──
        // V2.5.1 的 edit/shell 在 Code Mode(execute) 内执行，绕过 tool.execute.before，
        // 唯一可靠的事前拦截点是权限评估层：
        //   1. build 主会话 edit 命中 app/** → deny
        //   2. build 主会话 execute(Code Mode) → deny（工具回退直连，tool 钩子链接管）
        //   3. 所有 agent 的 shell → 跑 pre_tool.py 准入（含审计/denyWrite/注入检测），
        //      deny/ask 一律改写 effect=deny（ask 在权限层无法交互，fail-closed）
        if (typeof ctx.permission?.hook === "function") {
            await ctx.permission.hook("evaluate", (event: any) => {
                try {
                    const action = String(event?.action ?? "");
                    const resources: string[] = Array.isArray(event?.resources)
                        ? event.resources.map((r: any) => String(r))
                        : [];

                    if (event?.agent === "build") {
                        if (action === "execute") {
                            event.effect = "deny";
                            return;
                        }
                        if (action === "edit" && resources.some(isUnderApp) && !quickModeActive()) {
                            event.effect = "deny";
                            return;
                        }
                    }

                    // harness 自身保护：所有 agent（含 coder）一律 deny，quick 亦不放行
                    if (action === "edit" && resources.some(isUnderHarness)) {
                        event.effect = "deny";
                        return;
                    }

                    if (action === "shell") {
                        const command = resources.join(" ");
                        if (!command.trim()) return;
                        const r = spawnSync(
                            "python",
                            [".harness/hooks/pre_tool.py", command],
                            { cwd: ROOT, encoding: "utf-8", windowsHide: true },
                        );
                        if (r.error || (r.status !== 0 && r.status !== 1 && r.status !== 2)) {
                            event.effect = "deny";
                            return;
                        }
                        let out: { decision: string; reasons: string[] };
                        try {
                            out = JSON.parse(r.stdout);
                        } catch {
                            event.effect = "deny";
                            return;
                        }
                        if (out.decision === "deny" || out.decision === "ask") {
                            event.effect = "deny";
                        }
                    }
                } catch {
                    // 评估层异常不阻断权限流（权限系统自身规则仍在）
                }
            });
        }

        await ctx.tool.hook("execute.before", (event: ToolEvent) => {
            const tool = event?.tool ?? "";
            const args = event?.input ?? {};

            // ── app/** 编辑拦截 ──────────────────────────────────────────
            if (EDIT_TOOLS.has(tool)) {
                const paths = collectEditPaths(args);

                // harness 框架自身保护：所有 agent 一律拒绝（quick 亦不放行）
                if (paths.some(isUnderHarness)) {
                    throw new Error(
                        "pre-tool-gate: harness 框架文件（.harness/**）不允许在本会话修改" +
                        "（所有 agent 均不可，quick 模式亦不放行）。" +
                        "门禁拦截不是 bug，是纪律边界：请向用户上报，由用户在维护会话中确认后修改。"
                    );
                }

                if (paths.some(isUnderApp)) {
                    // quick 模式：用户确认后临时放开主会话直改 app/**
                    if (quickModeActive()) {
                        return;
                    }
                    const r = spawnSync(
                        "python",
                        [".harness/scripts/session_guard.py", String(event?.sessionID ?? "")],
                        { cwd: ROOT, encoding: "utf-8", windowsHide: true },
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

            // ── bash/shell 命令准入 ──────────────────────────────────────
            if (tool !== "bash" && tool !== "shell") return;
            const command = args?.command;
            if (!command) return;

            const r = spawnSync("python", [".harness/hooks/pre_tool.py", command], { cwd: ROOT, encoding: "utf-8", windowsHide: true });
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
                throw new Error(`pre_tool 拒绝执行:\n${out.reasons.join("\n")}`);
            }
            if (out.decision === "ask") {
                // ask = 需人工确认，错误信息带回命令哈希与批准指引；
                // 人工批准经 approve_cmd.py 写入 sentinel 白名单后放行
                throw new Error(`pre_tool 要求人工确认:\n${out.reasons.join("\n")}`);
            }
            // allow：放行；若已配置沙箱桥接，命令随后进入 sandbox_run.py
        });
    },
};
