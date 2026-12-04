// .opencode/plugins/sandbox-bridge/index.ts

// 沙箱桥接插件：将 bash 命令改写为通过 .harness/scripts/sandbox_run.py 执行
// sandbox_run.py 负责：读 policy.json → 起隔离环境 → 执行 → 回传 stdout/stderr/exit code
//
// opencode 插件规范：默认导出一个异步函数，返回钩子表；
// 不需要 @opencode/plugin 等外部依赖。

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };
type AfterOutput = { title: string; output: string; metadata: Record<string, any> };

export default async function SandboxBridge() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            if (input.tool !== "bash") return;

            const command = output.args?.command;
            if (!command) return;

            // 将命令改写为“通过 sandbox_run.py 执行”
            output.args.command = [
                "python", ".harness/scripts/sandbox_run.py",
                "--", command,
            ].join(" ");
        },

        "tool.execute.after": async (input: ToolHookInput, _output: AfterOutput) => {
            if (input.tool !== "bash") return;

            // 可选：根据沙箱输出的特定退出码或标记，在这里注入 AI 可见的消息
            // 例如：提示“此命令在沙箱中执行，宿主机未受影响”
        },
    };
}
