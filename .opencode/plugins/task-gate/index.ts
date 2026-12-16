// .opencode/plugins/task-gate/index.ts

// OpenCode 2.x 插件 API：钩子在 setup(ctx) 内经 ctx.tool.hook 注册（V1 返回钩子表被忽略）

// 任务门禁插件：
// 1. 拦截 post_task.py 命令，补全 taskId/doc-path，并同步执行门禁检查
// 2. 强制 subagent 派发前台执行（background=false）：后台派发后主会话回合即结束
//    进入 idle，子代理完成通知实测不可靠，流程会停摆
// 3. 禁止并发子代理派发（reviewer↔verifier 白名单对除外）
// 4. 派发 coder 前硬校验 sentinel.planGate == approved：文档未过计划门禁禁止编码

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { readFileSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";

type ToolEvent = { tool?: string; sessionID?: string; callID?: string; input?: Record<string, any> };

// 插件 server 进程的 cwd 不一定是项目根，一律以 ctx.location.directory 为基准
let ROOT = process.cwd();
const SENTINEL_REL = ".harness/sessions/sentinel-state.json";

// 并发拦截标记：超过 30 分钟视为孤儿标记（前次派发被中断未正常收尾），自动放行
let activeSubagent: { agent: string; startedAt: number } | null = null;
const SUBAGENT_STALE_MS = 30 * 60 * 1000;

// 允许并发的子代理对：reviewGate 与 testGate 是相互独立的门禁
const CONCURRENT_PAIRS: Record<string, Set<string>> = {
    reviewer: new Set(["verifier"]),
    verifier: new Set(["reviewer"]),
};

export default {
    id: "task-gate",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());
        await ctx.tool.hook("execute.before", (event: ToolEvent) => {
            const tool = event?.tool ?? "";
            const args = event?.input ?? {};

            if (tool === "subagent" || tool === "task") {
                const now = Date.now();
                const active = activeSubagent && now - activeSubagent.startedAt < SUBAGENT_STALE_MS;
                const agentName = String(args?.agent ?? args?.subagent_type ?? "unknown");

                // 并发拦截：仅放行 reviewer↔verifier 独立门禁对，其余一律拒绝
                if (active && !CONCURRENT_PAIRS[activeSubagent!.agent]?.has(agentName)) {
                    throw new Error(
                        `task-gate: 已有子代理（${activeSubagent!.agent}）在运行，禁止并发派发。` +
                        "请等待其完成并基于其结果行动；如怀疑上次派发被中断遗留孤儿会话，" +
                        "先用门禁脚本退出码核实状态，再重新派发。"
                    );
                }

                // 硬拦截：派发 coder 前必须 planGate == approved
                if (agentName === "coder") {
                    let planGate = "";
                    try {
                        planGate = String((JSON.parse(readFileSync(join(ROOT, SENTINEL_REL), "utf-8") ) as any).planGate ?? "");
                    } catch {
                        // 读不到 sentinel 按未批准处理，fail-closed
                    }
                    if (planGate !== "approved") {
                        throw new Error(
                            `task-gate: planGate=${planGate || "(missing)"}，未过计划门禁禁止编码。` +
                            "请先完成规划文档并通过 plan_gate.py（exit 0），" +
                            "并向用户展示文档要点、获得显式确认后，再派发 coder。"
                        );
                    }
                }

                // 强制前台派发：无论模型是否设置 background=true，一律改写为 false
                args.background = false;
                activeSubagent = { agent: agentName, startedAt: now };
                return;
            }

            // ── post_task.py 命令补参 ────────────────────────────────────
            if (tool !== "bash" && tool !== "shell") return;
            let cmd = args?.command ?? "";
            if (!/post_task\.py/.test(cmd)) return;

            let sentinel: { taskId?: string } = {};
            try {
                sentinel = JSON.parse(readFileSync(join(ROOT, SENTINEL_REL), "utf-8"));
            } catch {
                // 文件不存在或解析失败按空状态处理
            }
            const taskId = sentinel.taskId;
            if (!taskId) {
                throw new Error(
                    "task-gate: sentinel-state.json 中缺少 taskId。" +
                    "请先完成计划门禁批准，确保 taskId 已写入状态文件。"
                );
            }

            if (!/--task-id\s+\S+/.test(cmd)) {
                cmd += ` --task-id ${taskId}`;
            }
            if (!/--doc-path\s+\S+/.test(cmd)) {
                const prefix = taskId.startsWith("BUG-") ? "bugfixes" : "features";
                const docPath = `.harness/deliverables/${prefix}/${taskId}.md`;
                cmd += ` --doc-path ${docPath}`;
            }

            args.command = cmd;

            // 同步执行门禁，非零即阻断（命令以 python 开头，去掉首段取脚本参数）
            const r = spawnSync("python", cmd.split(" ").slice(1), { cwd: ROOT, encoding: "utf-8", windowsHide: true });
            if (r.status !== 0) {
                throw new Error(`task-gate 门禁未通过:\n${r.stdout}\n${r.stderr}`);
            }
        });

        await ctx.tool.hook("execute.after", (event: ToolEvent) => {
            // 子代理运行结束（成功或失败）即清除并发标记，放行下一次派发
            if (event?.tool === "subagent" || event?.tool === "task") {
                activeSubagent = null;
            }
        });
    },
};
