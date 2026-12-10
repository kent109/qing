// .opencode/plugins/metrics-gate/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 度量门禁插件：Python 文件编辑完成后运行 .harness/scripts/post_edit.py 检查 code_spec 度量

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };
type AfterOutput = { title: string; output: string; metadata: Record<string, any> };

const FILE_TOOLS = ["edit", "write", "patch"];

async function MetricsGate() {
    // after 钩子拿不到 args，先在 before 阶段按 callID 记录被编辑的文件路径
    const pending = new Map<string, string>();

    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            if (!FILE_TOOLS.includes(input.tool)) return;

            const filePath =
                output.args?.filePath ||
                output.args?.path ||
                output.args?.file_path;
            if (!filePath || !filePath.endsWith(".py")) return;

            pending.set(input.callID, filePath);
        },

        "tool.execute.after": async (input: ToolHookInput, _output: AfterOutput) => {
            const filePath = pending.get(input.callID);
            pending.delete(input.callID);
            if (!filePath) return;

            const result = spawnSync(
                "python",
                [".harness/scripts/post_edit.py", filePath],
                { encoding: "utf-8" }
            );

            if (result.status !== 0) {
                // 抛出错误 → 模型收到违规列表（注意：after 钩子触发时编辑已落盘，此处是事后拦截）
                throw new Error(
                    `code_spec 度量门禁未通过，违规列表如下:\n${result.stdout || result.stderr}`
                );
            }
        },
    };
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "metrics-gate",
  setup: MetricsGate,
};
