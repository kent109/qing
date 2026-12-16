// .opencode/plugins/sandbox-bridge/index.ts

// OpenCode 2.x 插件 API：钩子在 setup(ctx) 内经 ctx.tool.hook 注册（V1 返回钩子表被忽略）

// 沙箱桥接插件：将 bash/shell 命令改写为通过 .harness/scripts/sandbox_run.py 执行
// sandbox_run.py 负责：读 policy.json → 起隔离环境 → 执行 → 回传 stdout/stderr/exit code

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { readFileSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";

type ToolEvent = { tool?: string; input?: Record<string, any> };

// 插件 server 进程的 cwd 不一定是项目根，一律以 ctx.location.directory 为基准
let ROOT = process.cwd();

// 沙箱豁免白名单（来自 policy.json 的 sandbox.exemptPrefixes）
let exemptPrefixes: string[] | null = null;
function loadExemptPrefixes(): string[] {
    if (exemptPrefixes) return exemptPrefixes;
    try {
        const policy = JSON.parse(
            readFileSync(join(ROOT, ".harness/sandbox/policy.json"), "utf-8")
        );
        const list = policy?.sandbox?.exemptPrefixes;
        exemptPrefixes = Array.isArray(list) ? list : [];
    } catch {
        exemptPrefixes = []; // 读不到配置按不豁免处理，fail-closed
    }
    return exemptPrefixes;
}

function isExempt(command: string): boolean {
    const trimmed = command.trim();
    return loadExemptPrefixes().some((p) => trimmed.startsWith(p));
}

// 沙箱解释器探测（结果缓存）
let sandboxPython: string | null = null;
function resolvePython(): string {
    if (sandboxPython) return sandboxPython;
    for (const cand of ["python3", "python"]) {
        const r = spawnSync(cand, ["-c", "import docker, os; assert hasattr(os, 'getuid')"], {
            encoding: "utf-8", windowsHide: true,
        });
        if (r.status === 0) {
            sandboxPython = cand;
            return cand;
        }
    }
    // 都不可用：回退 python3，让命令报出明确的环境错误而非静默换路径
    return "python3";
}

export default {
    id: "sandbox-bridge",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());
        await ctx.tool.hook("execute.before", (event: ToolEvent) => {
            const tool = event?.tool ?? "";
            if (tool !== "bash" && tool !== "shell") return;

            const args = event?.input ?? {};
            const command = args?.command;
            if (!command) return;

            // 豁免白名单命中：确定性命令直接执行，不进沙箱
            if (isExempt(command)) return;

            // 将命令改写为“通过 sandbox_run.py 执行”
            args.command = [
                resolvePython(), join(ROOT, ".harness/scripts/sandbox_run.py"),
                "--", command,
            ].join(" ");
        });
    },
};
