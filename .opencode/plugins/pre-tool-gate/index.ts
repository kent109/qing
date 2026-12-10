// .opencode/plugins/pre-tool-gate/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 工具前置门禁插件：bash 命令执行前先过 .harness/scripts/pre_tool.py 危险模式检查

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };

async function PreToolGate() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            if (input.tool !== "bash") return;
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
