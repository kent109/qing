// .opencode/plugins/gate-consumer/index.ts

// OpenCode 2.x 插件 API：钩子在 setup(ctx) 内经 ctx.tool.hook 注册（V1 返回钩子表被忽略）

// 门禁消费插件：拦截门禁脚本命令并同步执行，通过后把原命令替换为无操作，避免二次执行

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolEvent = { tool?: string; input?: Record<string, any> };

const GATED_SCRIPTS = [
    { pattern: /review_gate\.py/, name: "reviewGate" },
    { pattern: /test_gate\.py/, name: "testGate" },
    { pattern: /build_debug\.py/, name: "buildGate" },
];

// 插件 server 进程的 cwd 不一定是项目根，一律以 ctx.location.directory 为基准
let ROOT = process.cwd();

export default {
    id: "gate-consumer",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());
        await ctx.tool.hook("execute.before", (event: ToolEvent) => {
            const tool = event?.tool ?? "";
            if (tool !== "bash" && tool !== "shell") return;
            const args = event?.input ?? {};
            const cmd = args?.command ?? "";

            const gated = GATED_SCRIPTS.find((g) => g.pattern.test(cmd));
            if (!gated) return;

            // 在钩子内同步执行门禁脚本
            const r =
                process.platform === "win32"
                    ? spawnSync(cmd, { cwd: ROOT, encoding: "utf-8", shell: true })
                    : spawnSync("bash", ["-lc", cmd], { cwd: ROOT, encoding: "utf-8", windowsHide: true });

            if (r.error || r.status !== 0) {
                const detail = ((r.error?.message || "") + (r.stdout || "") + (r.stderr || "")).trim();
                throw new Error(
                    `${gated.name} 未通过，执行已阻断:\n${detail.slice(-2000)}`
                );
            }

            // 门禁通过：把原始命令替换为跨平台无操作，避免脚本被二次执行
            args.command = "cd .";
        });
    },
};
