// .opencode/plugins/metrics-gate/index.ts

// OpenCode 2.x 插件 API：钩子在 setup(ctx) 内经 ctx.tool.hook 注册（V1 返回钩子表被忽略）

// 度量门禁插件：代码文件编辑完成后运行 .harness/hooks/post_edit.py 检查 CODE_SPEC 度量

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { spawnSync } from "node:child_process";

type ToolEvent = { tool?: string; callID?: string; input?: Record<string, any> };

// 插件 server 进程的 cwd 不一定是项目根（实测可能是用户主目录），
// 一律以 ctx.location.directory（插件加载位置）为基准
let ROOT = process.cwd();

const FILE_TOOLS = ["edit", "write", "patch", "multiedit"];
// 与 post_edit.py 支持的栈保持一致（py/java/kt/ts/js/vue）
const TRACKED_EXT = [".py", ".java", ".kt", ".ts", ".js", ".vue"];

function trackedPath(args: Record<string, any> | undefined): string | null {
    const filePath =
        args?.filePath || args?.path || args?.file_path;
    if (!filePath || typeof filePath !== "string") return null;
    const lower = filePath.toLowerCase();
    return TRACKED_EXT.some((e) => lower.endsWith(e)) ? filePath : null;
}

export default {
    id: "metrics-gate",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());
        // after 钩子可能拿不到 args，先在 before 阶段按 callID 记录被编辑的文件路径
        const pending = new Map<string, string>();

        await ctx.tool.hook("execute.before", (event: ToolEvent) => {
            if (!FILE_TOOLS.includes(event?.tool ?? "")) return;
            const filePath = trackedPath(event?.input);
            if (!filePath) return;
            pending.set(String(event?.callID ?? "last"), filePath);
        });

        await ctx.tool.hook("execute.after", (event: ToolEvent) => {
            // 必须按工具名过滤：read/grep 的 input 里也有 path 字段（且常以
            // 代码扩展名结尾），不过滤会把"读文件"误当成"编辑"触发度量门禁
            // （2026-12-27 实证：read LrcFetcher.kt / grep review_gate.py 被拦）。
            // tool 字段缺失的版本回退到 before 阶段的 pending 记录判定。
            const callID = String(event?.callID ?? "last");
            if (!FILE_TOOLS.includes(event?.tool ?? "") && !pending.has(callID)) return;
            // 优先用 after 事件自带的 input（若该版本提供），否则回退 before 阶段的记录
            const filePath = trackedPath(event?.input) ?? pending.get(callID);
            pending.delete(callID);
            if (!filePath) return;

            const result = spawnSync(
                "python",
                [".harness/hooks/post_edit.py", filePath],
                { cwd: ROOT, encoding: "utf-8", windowsHide: true }
            );

            if (result.status !== 0) {
                // 抛出错误 → 模型收到违规列表（after 触发时编辑已落盘，此处是事后拦截）
                throw new Error(
                    `CODE_SPEC 度量门禁未通过，违规列表如下:\n${result.stdout || result.stderr}`
                );
            }
        });
    },
};
