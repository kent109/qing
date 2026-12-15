// .opencode/plugins/gate-consumer/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 门禁消费插件：拦截门禁脚本命令并同步执行，通过后把原命令替换为无操作，避免二次执行

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };

const GATED_SCRIPTS = [
    { pattern: /review_gate\.py/, name: "reviewGate" },
    { pattern: /test_gate\.py/, name: "testGate" },
    { pattern: /build_debug\.py/, name: "buildGate" },
];

async function GateConsumer() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            // opencode 新版把 bash 工具改名为 shell（2026-12-10 起），两个名字都接受
            if (input.tool !== "bash" && input.tool !== "shell") return;
            const cmd = output.args?.command ?? "";

            const gated = GATED_SCRIPTS.find((g) => g.pattern.test(cmd));
            if (!gated) return;

            // 在钩子内同步执行门禁脚本
            // Windows 无 bash/-lc 且无 `true` 命令，走默认 shell
            const r =
                process.platform === "win32"
                    ? spawnSync(cmd, { cwd: process.cwd(), encoding: "utf-8", shell: true })
                    : spawnSync("bash", ["-lc", cmd], { cwd: process.cwd(), encoding: "utf-8" });

            if (r.error || r.status !== 0) {
                const detail = ((r.error?.message || "") + (r.stdout || "") + (r.stderr || "")).trim();
                throw new Error(
                    `${gated.name} 未通过，执行已阻断:\n${detail.slice(-2000)}`
                );
            }

            // 门禁通过：把原始命令替换为跨平台无操作，避免脚本被二次执行
            output.args.command = "cd .";
        },
    };
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "gate-consumer",
  setup: GateConsumer,
};
