// .opencode/plugins/sandbox-bridge/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 沙箱桥接插件：将 bash 命令改写为通过 .harness/scripts/sandbox_run.py 执行
// sandbox_run.py 负责：读 policy.json → 起隔离环境 → 执行 → 回传 stdout/stderr/exit code
//
// opencode 插件规范：默认导出一个异步函数，返回钩子表；
// 不需要 @opencode/plugin 等外部依赖。

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };
type AfterOutput = { title: string; output: string; metadata: Record<string, any> };

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { readFileSync } from "node:fs";

// 沙箱豁免白名单（来自 policy.json 的 sandbox.exemptPrefixes）：
// 仓库可控的确定性命令（harness 脚本/hooks、git 只读）不进沙箱，直接执行。
// 豁免依据是命令内容而非"主/子 agent 身份"——两者的威胁模型相同。
let exemptPrefixes: string[] | null = null;
function loadExemptPrefixes(): string[] {
    if (exemptPrefixes) return exemptPrefixes;
    try {
        const policy = JSON.parse(
            readFileSync(".harness/sandbox/policy.json", "utf-8")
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

// 沙箱解释器探测（结果缓存）：sandbox_run.py 依赖 os.getuid（POSIX 专有），
// 设计执行环境是 WSL2/Ubuntu——那里通常只有 python3 没有 python；
// 而 Git Bash 环境往往相反。按顺序探测首个能 import docker 的解释器。
let sandboxPython: string | null = null;
function resolvePython(): string {
    if (sandboxPython) return sandboxPython;
    for (const cand of ["python3", "python"]) {
        const r = spawnSync(cand, ["-c", "import docker, os; assert hasattr(os, 'getuid')"], {
            encoding: "utf-8",
        });
        if (r.status === 0) {
            sandboxPython = cand;
            return cand;
        }
    }
    // 都不可用：回退 python3，让命令报出明确的环境错误而非静默换路径
    return "python3";
}

async function SandboxBridge() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            // opencode 新版把 bash 工具改名为 shell（2026-12-10 起），两个名字都接受
            if (input.tool !== "bash" && input.tool !== "shell") return;

            const command = output.args?.command;
            if (!command) return;

            // 豁免白名单命中：确定性命令直接执行，不进沙箱
            if (isExempt(command)) return;

            // 将命令改写为“通过 sandbox_run.py 执行”
            output.args.command = [
                resolvePython(), ".harness/scripts/sandbox_run.py",
                "--", command,
            ].join(" ");
        },

        "tool.execute.after": async (input: ToolHookInput, _output: AfterOutput) => {
            if (input.tool !== "bash" && input.tool !== "shell") return;

            // 可选：根据沙箱输出的特定退出码或标记，在这里注入 AI 可见的消息
            // 例如：提示“此命令在沙箱中执行，宿主机未受影响”
        },
    };
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "sandbox-bridge",
  setup: SandboxBridge,
};
