// .opencode/plugins/state-injector/index.ts

// 状态注入插件：在每个会话的 system 消息中注入上次会话的 current_state.md 和 sentinel 门禁状态摘要，帮助 coder 理解当前任务状态和阻塞点。

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { readFileSync, existsSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";

type SystemTransformInput = { sessionID: string; model: unknown };
type SystemTransformOutput = { system: string[] };

const SESSIONS = join(process.cwd(), ".harness/sessions");
const CURRENT_STATE_PATH = join(SESSIONS, "current_state.md");
const SENTINEL_PATH = join(SESSIONS, "sentinel-state.json");

// 会话级去重：每个 sessionID 只注入一次
const injectedSessions = new Set<string>();

function readFileSafe(path: string): string | null {
    if (!existsSync(path)) return null;
    try {
        return readFileSync(path, "utf-8").trim();
    } catch {
        return null;
    }
}

function buildInjection(): string | null {
    const parts: string[] = [];

    // 1. 注入 current_state.md
    const currentState = readFileSafe(CURRENT_STATE_PATH);
    if (currentState) {
        parts.push(
            "【Harness 当前任务状态】\n" +
            "以下是本项目上一次会话结束时保存的状态。请基于此状态决定本次会话的起点，" +
            "不要忽略其中的待办或阻塞项：\n\n" +
            currentState
        );
    }

    // 2. 注入 sentinel 门禁状态摘要
    const sentinelRaw = readFileSafe(SENTINEL_PATH);
    if (sentinelRaw) {
        try {
            const s = JSON.parse(sentinelRaw);
            const gateLines = [
                `任务 ID：${s.taskId ?? "未设置"}`,
                `planGate：${s.planGate ?? "未知"}`,
                `reviewGate：${s.reviewGate ?? "未知"}`,
                `buildGate：${s.buildGate ?? "未知"}`,
                `testGate：${s.testGate ?? "未知"}`,
            ];
            if (Array.isArray(s.lastArtifacts) && s.lastArtifacts.length) {
                gateLines.push("上次构建产物：");
                s.lastArtifacts.forEach((a: string) => gateLines.push(`  - ${a}`));
            }
            if (s.lastBuildLog) {
                gateLines.push(`上次构建日志：${s.lastBuildLog}`);
            }
            parts.push("【Harness 门禁状态】\n" + gateLines.join("\n"));
        } catch {
            // sentinel 解析失败时不注入，避免污染上下文
        }
    }

    if (!parts.length) return null;

    return (
        parts.join("\n\n") +
        "\n\n【执行约束】\n" +
        "- 如果 reviewGate/buildGate/testGate 中有 failed，不得直接开始新编码，应先处理失败项。\n" +
        "- 如果存在未回答的阻塞性问题，先向用户澄清，不要自行假设。\n" +
        "- 不要忽略 current_state.md 中记录的阻塞点或待办事项。"
    );
}

export default async function StateInjector() {
    return {
        "experimental.chat.system.transform": async (
            input: SystemTransformInput,
            output: SystemTransformOutput
        ) => {
            const sessionID = input.sessionID;
            if (!sessionID) return;
            if (injectedSessions.has(sessionID)) return;

            const injection = buildInjection();
            if (!injection) return;

            if (Array.isArray(output.system)) {
                output.system.push(injection);
            }

            injectedSessions.add(sessionID);
        },
    };
}