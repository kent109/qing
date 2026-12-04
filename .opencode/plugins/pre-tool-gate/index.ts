// .opencode/plugins/pre-tool-gate/index.ts

// 工具前置门禁插件：bash 命令执行前先过 .harness/scripts/pre_tool.py 危险模式检查

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };

export default async function PreToolGate() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            if (input.tool !== "bash") return;
            const command = output.args?.command;
            if (!command) return;

            const r = spawnSync("python", [".harness/scripts/pre_tool.py", command], { encoding: "utf-8" });
            let out: { decision: string; reasons: string[] };
            try { out = JSON.parse(r.stdout); } catch { return; }

            if (out.decision === "deny") {
                // 抛错会中断本次工具调用
                throw new Error(`pre_tool 拒绝执行:\n${out.reasons.join("\n")}`);
            }
            if (out.decision === "ask") {
                // 借助 OpenCode 的 permission.ask 或直接抛错要求人工确认
                throw new Error(`pre_tool 要求人工确认:\n${out.reasons.join("\n")}`);
            }
            // allow：放行；若已配置沙箱桥接，命令随后进入 sandbox_run.py
        },
    };
}
