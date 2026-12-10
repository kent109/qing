// .opencode/plugins/task-gate/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 任务门禁插件：拦截 post_task.py 命令，补全 taskId/doc-path，并同步执行门禁检查

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";
// @ts-ignore - 同上
import { readFileSync } from "node:fs";

type ToolHookInput = { tool: string; sessionID: string; callID: string };
type BeforeOutput = { args: Record<string, any> };

const SENTINEL_PATH = ".harness/sessions/sentinel-state.json";

async function TaskGate() {
    return {
        "tool.execute.before": async (input: ToolHookInput, output: BeforeOutput) => {
            if (input.tool !== "bash") return;
            let cmd = output.args?.command ?? "";
            if (!/post_task\.py/.test(cmd)) return;

            // 1. 读取 taskId（sentinel-state.json 由 .harness/hooks 读写，位于 .harness/sessions/）
            let sentinel: { taskId?: string } = {};
            try {
                sentinel = JSON.parse(readFileSync(SENTINEL_PATH, "utf-8"));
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

            // 2. 补全 --task-id（若缺失）
            if (!/--task-id\s+\S+/.test(cmd)) {
                cmd += ` --task-id ${taskId}`;
            }

            // 3. 补全 --doc-path（若缺失）
            if (!/--doc-path\s+\S+/.test(cmd)) {
                const prefix = taskId.startsWith("BUG-") ? "bugfixes" : "features";
                const docPath = `.harness/deliverables/${prefix}/${taskId}.md`;
                cmd += ` --doc-path ${docPath}`;
            }

            // 4. 用补全后的命令替换原始输入
            output.args.command = cmd;

            // 5. 同步执行门禁，非零即阻断（命令以 python 开头，去掉首段取脚本参数）
            const r = spawnSync("python", cmd.split(" ").slice(1), { encoding: "utf-8" });
            if (r.status !== 0) {
                throw new Error(`task-gate 门禁未通过:\n${r.stdout}\n${r.stderr}`);
            }
        },
    };
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "task-gate",
  setup: TaskGate,
};
