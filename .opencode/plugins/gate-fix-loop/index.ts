// .opencode/plugins/gate-fix-loop/index.ts

// 门禁阻断循环修复插件：监听idle钩子，门禁检查完成后判断是否阻断，在主Agent中编排循环修复，避免在子会话中重复执行。

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { readFileSync, existsSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";
// @ts-ignore - 同上
import { spawnSync } from "node:child_process";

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

// finalize 注入去重窗口：5 分钟内不重复注入（与 sentinel_set.py --cas 的秒数保持一致）
const FINALIZE_DEDUP_WINDOW_MS = 5 * 60 * 1000;
const FINALIZE_DEDUP_WINDOW_SEC = 300;
// preview 提示去重窗口：人工测试期间不应反复注入，30 分钟内只提示一次
const PREVIEW_HINT_WINDOW_SEC = 1800;

const GATE_CONFIG: Record<
  string,
  {
    failureFile: string;
    policy: "hybrid" | "ask_if_env";
    maxRounds: number;
    buildFixPrompt: (detail: string) => string;
  }
> = {
  planGate: {
    failureFile: "pending_plan_failure.md",
    policy: "hybrid",
    maxRounds: 3,
    buildFixPrompt: (detail) =>
      [
        "计划门禁未通过。请通过 task 调用 planner，修订需求/修复文档以解决以下问题（不要手动改 sentinel）：",
        detail.slice(0, 6000),
        "修订后重新运行 `python .harness/scripts/plan_gate.py --doc-path <文档路径>`。",
      ].join("\n"),
  },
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
  manualGate: {
    failureFile: "pending_manual_failure.md",
    policy: "hybrid",
    maxRounds: 3,
    buildFixPrompt: (detail) =>
      [
        "人工本地测试未通过。请通过 task 调用 coder，修复以下人工反馈的问题：",
        detail.slice(0, 6000),
        "修复后重走 review/test/build 门禁，再运行 `python .harness/scripts/deliver.py --task-id <ID> --preview`",
        "重新部署供人工测试。",
      ].join("\n"),
  },
};

// key = 目标会话 ID，value = { gateName: 已执行轮数 }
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

function readSentinel(): Record<string, unknown> | null {
  if (!existsSync(SENTINEL_PATH)) return null;
  try {
    return JSON.parse(readFileSync(SENTINEL_PATH, "utf-8"));
  } catch {
    return null;
  }
}

// sentinel 写操作统一委托给 .harness/scripts/sentinel_set.py：
// 插件进程无法与 Python 脚本共享文件锁，直写文件存在并发丢更新窗口。

function shouldTriggerFinalize(sentinel: Record<string, unknown>): boolean {
  // 已完成 → 不再触发
  if (sentinel.status === "completed") return false;

  // 四态必须就绪（manualGate 为人工批准，值是 approved）
  if (sentinel.reviewGate !== "passed") return false;
  if (sentinel.testGate !== "passed") return false;
  if (sentinel.buildGate !== "passed") return false;
  if (sentinel.manualGate !== "approved") return false;

  // 去重窗口
  const requestedAt = sentinel.finalizeRequestedAt as string | undefined;
  if (requestedAt) {
    const age = Date.now() - new Date(requestedAt).getTime();
    if (!Number.isNaN(age) && age < FINALIZE_DEDUP_WINDOW_MS) return false;
  }
  return true;
}

async function resolveTargetSession(
  client: PluginCtx["client"],
  idleSessionID: string
): Promise<string> {
  try {
    const res = await client.session.get({ path: { id: idleSessionID } });
    const parentID = res?.data?.parentID;
    if (parentID) return parentID;
  } catch {
    // 无法解析父会话时回退到当前会话
  }
  return idleSessionID;
}

async function injectPrompt(
  client: PluginCtx["client"],
  sessionID: string,
  text: string
): Promise<void> {
  await client.session.prompt({
    path: { id: sessionID },
    body: { parts: [{ type: "text", text }] },
  });
}

export default async function GateFixLoop(ctx: PluginCtx) {
  const { client } = ctx;

  return {
    event: async ({
      event,
    }: {
      event: { type: string; properties?: { sessionID?: string } };
    }) => {
      if (event.type !== "session.idle") return;
      const idleSessionID = event.properties?.sessionID;
      if (!idleSessionID) return;

      // 兜底 1：主会话和子会话都监听；有 parentID 注入父会话，否则注入当前会话
      const targetSessionID = await resolveTargetSession(client, idleSessionID);

      const sentinel = readSentinel();
      if (!sentinel) return;

      // 已完成 → 什么都不做
      if (sentinel.status === "completed") return;

      const counter = rounds.get(targetSessionID) ?? {};

      // ---- 分支 1：有 failed gate → 修复循环 ----
      const hasFailed = Object.keys(GATE_CONFIG).some(
        (gateName) => sentinel[gateName] === "failed"
      );

      if (hasFailed) {
        for (const [gateName, cfg] of Object.entries(GATE_CONFIG)) {
          if (sentinel[gateName] !== "failed") continue;

          const failurePath = join(SESSIONS, cfg.failureFile);
          if (!existsSync(failurePath)) continue;

          const detail = readFileSync(failurePath, "utf-8");

          // build 的环境类失败：直接转人工，不注入修复
          if (
            gateName === "buildGate" &&
            cfg.policy === "ask_if_env" &&
            isEnvironmentFailure(detail)
          ) {
            await injectPrompt(
              client,
              targetSessionID,
              `buildGate 失败属于环境问题，已停止自动修复循环。请人工查看 ${failurePath}。`
            );
            counter[gateName] = 0;
            rounds.set(targetSessionID, counter);
            continue;
          }

          const count = counter[gateName] ?? 0;
          if (count >= cfg.maxRounds) {
            await injectPrompt(
              client,
              targetSessionID,
              `${gateName} 已达到最大自动修复轮数（${cfg.maxRounds}），停止自动循环。请人工查看 ${failurePath}。`
            );
            counter[gateName] = 0;
            rounds.set(targetSessionID, counter);
            continue;
          }

          counter[gateName] = count + 1;
          rounds.set(targetSessionID, counter);

          await injectPrompt(
            client,
            targetSessionID,
            [
              `gate-fix-loop: ${gateName} 未通过（第 ${count + 1}/${cfg.maxRounds} 轮）。`,
              "",
              cfg.buildFixPrompt(detail),
            ].join("\n")
          );
        }
        return; // 有 failed 时不进入 finalize
      }

      // ---- 分支 2.5：机器门禁全绿但人工测试未登记 → 提示 preview 部署 ----
      if (
        sentinel.reviewGate === "passed" &&
        sentinel.testGate === "passed" &&
        sentinel.buildGate === "passed" &&
        sentinel.manualGate === "pending" &&
        sentinel.status !== "completed"
      ) {
        // CAS 写去重时间戳：窗口内已提示过（exit 3）则跳过，避免人工测试期间每次 idle 都重复注入
        const script = join(process.cwd(), ".harness/scripts/sentinel_set.py");
        const cas = spawnSync(
            "python",
            [
                script,
                "--cas",
                "previewHintAt",
                String(PREVIEW_HINT_WINDOW_SEC),
                `"${new Date().toISOString()}"`,
            ],
            { cwd: process.cwd(), encoding: "utf-8" }
        );
        if (cas.status === 3) return; // 30 分钟窗口内刚提示过

        const taskId = (sentinel.taskId as string) ?? "<unknown>";
        const promptLines = [
          "机器门禁已全绿（reviewGate / testGate / buildGate = passed），",
          "但 manualGate 仍为 pending——业务正确性需要人工本地测试确认。",
          "",
          "请执行 preview 部署（本机 debug，不归档不提交）：",
          "",
          "```",
          `python .harness/scripts/deliver.py --task-id ${taskId} --preview`,
          "```",
          "",
          "部署后请用户人工测试，并运行 manual_gate.py --approve / --reject 登记结论。",
        ];
        if (cas.status !== 0) {
          promptLines.push(
            "",
            "注意：previewHintAt 写入失败（插件侧），去重窗口失效，可能重复触发 preview 提示，请检查 python 环境。"
          );
        }
        await injectPrompt(client, targetSessionID, promptLines.join("\n"));
        return;
      }

      // ---- 分支 2：四态就绪且未完成 → 触发 finalize ----
      if (shouldTriggerFinalize(sentinel)) {
        // CAS 写去重时间戳：窗口内已被其他会话写入（exit 3）则跳过本次注入，防双注入
        const script = join(process.cwd(), ".harness/scripts/sentinel_set.py");
        const cas = spawnSync(
            "python",
            [
                script,
                "--cas",
                "finalizeRequestedAt",
                String(FINALIZE_DEDUP_WINDOW_SEC),
                `"${new Date().toISOString()}"`,
            ],
            { cwd: process.cwd(), encoding: "utf-8" }
        );
        if (cas.status === 3) return; // 刚注入过，去重窗口内
        const tsWriteOk = cas.status === 0;

        const taskId = (sentinel.taskId as string) ?? "<unknown>";
        const promptLines = [
          "全部门禁已通过（reviewGate / testGate / buildGate = passed，manualGate = approved）。",
          "",
          "请执行交付编排（归档 → commit/push → debug 部署）：",
          "",
          "```",
          `python .harness/scripts/deliver.py --task-id ${taskId} --env debug`,
          "```",
          "",
          "deliver.py 步骤幂等，失败即短路。若 deploy 失败，查看 `.harness/sessions/pending_deploy_failure.md`。",
          "生产部署请手动执行 `--env production`，需先设置 sentinel 中的 `productionDeployApproved`。",
        ];
        if (!tsWriteOk) {
          promptLines.push(
            "",
            "注意：finalizeRequestedAt 写入失败（插件侧），去重窗口失效，可能重复触发交付提示，请检查 python 环境。"
          );
        }
        await injectPrompt(client, targetSessionID, promptLines.join("\n"));
      }
    },
  };
}