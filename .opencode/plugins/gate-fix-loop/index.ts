// .opencode/plugins/gate-fix-loop/index.ts

// 门禁阻断循环修复插件：监听idle钩子，门禁检查完成后判断是否阻断，在主Agent中编排循环修复，避免在子会话中重复执行。

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { readFileSync, existsSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";

type PluginCtx = {
  client: {
    session: {
      get: (opts: { path: { id: string } }) => Promise<{ data?: { parentID?: string } }>;
      prompt: (opts: {
        path: { id: string };
        body: { parts: Array<{ type: "text"; text: string }> };
      }) => Promise<unknown>;
    };
  };
};

const SESSIONS = join(process.cwd(), ".harness/sessions");
const SENTINEL_PATH = join(SESSIONS, "sentinel-state.json");

const GATE_CONFIG: Record<
  string,
  {
    failureFile: string;
    policy: "hybrid" | "ask_if_env";
    maxRounds: number;
    buildFixPrompt: (detail: string) => string;
  }
> = {
  reviewGate: {
    failureFile: "pending_review_failure.md",
    policy: "hybrid",
    maxRounds: 3,
    buildFixPrompt: (detail) =>
      [
        "审查未通过。请通过 task 调用 coder，修复以下 P0/P1 审查发现：",
        detail.slice(0, 6000),
        "修复后重新运行 `python .harness/scripts/review_gate.py --phase mechanical`，",
        "然后重新调用 reviewer 进行语义审查。",
      ].join("\n"),
  },
  testGate: {
    failureFile: "pending_test_failure.md",
    policy: "hybrid",
    maxRounds: 3,
    buildFixPrompt: (detail) =>
      [
        "测试门禁未通过。请通过 task 调用 coder，执行以下修复任务：",
        detail.slice(0, 6000),
        "要求：先运行最窄的相关测试复现失败，定位根因，一次只修一个根因，",
        "修复后重新运行 `python .harness/scripts/test_gate.py --task-id <ID>`。",
      ].join("\n"),
  },
  buildGate: {
    failureFile: "pending_build_failure.md",
    policy: "ask_if_env",
    maxRounds: 2,
    buildFixPrompt: (detail) =>
      [
        "打包门禁未通过。请先判断失败性质：",
        "若错误包含编译错误（cannot find symbol / Compilation error / syntax error），",
        "通过 task 调用 coder 修复；若错误是环境类（SDK location / JAVA_HOME / dependencies），",
        "不要自动修复，直接向用户报告并等待人工处理。",
        "",
        detail.slice(0, 4000),
      ].join("\n"),
  },
};

// key = 主会话 ID（或当前 idle 会话 ID 回退值），value = { gateName: 已执行轮数 }
const rounds = new Map<string, Record<string, number>>();

function isEnvironmentFailure(detail: string): boolean {
  const envPatterns = [
    /SDK location not found/i,
    /JAVA_HOME is not set/i,
    /Could not resolve dependencies/i,
    /No such file or directory.*sdk/i,
    /ANDROID_HOME/i,
    /gradle.*daemon.*disappeared/i,
  ];
  return envPatterns.some((p) => p.test(detail));
}

export default async function GateFixLoop(ctx: PluginCtx) {
  const { client } = ctx;

  return {
    event: async ({ event }: { event: { type: string; properties?: { sessionID?: string } } }) => {
      if (event.type !== "session.idle") return;
      const idleSessionID = event.properties?.sessionID;
      if (!idleSessionID) return;

      // 解析目标会话：优先取父会话（主 Agent 会话）
      let targetSessionID = idleSessionID;
      try {
        const res = await client.session.get({ path: { id: idleSessionID } });
        const parentID = res?.data?.parentID;
        if (parentID) targetSessionID = parentID;
      } catch {
        // 无法解析父会话时，回退到当前 idle 会话
      }

      // 读取门禁状态
      if (!existsSync(SENTINEL_PATH)) return;
      let sentinel: Record<string, unknown>;
      try {
        sentinel = JSON.parse(readFileSync(SENTINEL_PATH, "utf-8"));
      } catch {
        return;
      }

      const counter = rounds.get(targetSessionID) ?? {};

      // 按配置顺序检查失败的 gate（review → test → build）
      for (const [gateName, cfg] of Object.entries(GATE_CONFIG)) {
        if (sentinel[gateName] !== "failed") continue;

        const failurePath = join(SESSIONS, cfg.failureFile);
        if (!existsSync(failurePath)) continue;

        const detail = readFileSync(failurePath, "utf-8");

        // build 的特殊分派：环境类失败直接转人工
        if (gateName === "buildGate" && cfg.policy === "ask_if_env") {
          if (isEnvironmentFailure(detail)) {
            await client.session.prompt({
              path: { id: targetSessionID },
              body: {
                parts: [
                  {
                    type: "text",
                    text:
                      `buildGate 失败属于环境问题，已停止自动修复循环。` +
                      `请人工查看 ${failurePath}。`,
                  },
                ],
              },
            });
            counter[gateName] = 0;
            rounds.set(targetSessionID, counter);
            continue;
          }
        }

        const count = counter[gateName] ?? 0;
        if (count >= cfg.maxRounds) {
          await client.session.prompt({
            path: { id: targetSessionID },
            body: {
              parts: [
                {
                  type: "text",
                  text:
                    `${gateName} 已达到最大自动修复轮数（${cfg.maxRounds}），停止自动循环。` +
                    `请人工查看 ${failurePath} 并决定下一步。`,
                },
              ],
            },
          });
          counter[gateName] = 0;
          rounds.set(targetSessionID, counter);
          continue;
        }

        counter[gateName] = count + 1;
        rounds.set(targetSessionID, counter);

        await client.session.prompt({
          path: { id: targetSessionID },
          body: {
            parts: [
              {
                type: "text",
                text: [
                  `gate-fix-loop: ${gateName} 未通过（第 ${count + 1}/${cfg.maxRounds} 轮）。`,
                  "",
                  cfg.buildFixPrompt(detail),
                ].join("\n"),
              },
            ],
          },
        });
      }
    },
  };
}