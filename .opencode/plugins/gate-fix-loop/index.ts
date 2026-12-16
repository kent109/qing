// .opencode/plugins/gate-fix-loop/index.ts

// OpenCode 2.x 插件契约：default 导出须为 { id, setup } 对象（v1 的裸 async 函数导出会加载失败）

// 门禁阻断循环修复插件：监听idle钩子，门禁检查完成后判断是否阻断，在主Agent中编排循环修复，避免在子会话中重复执行。

// @ts-ignore - 项目未安装 @types/node；opencode 用 Bun 加载插件，node 内置模块运行时可用
import { readFileSync, existsSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";
// @ts-ignore - 同上
import { spawnSync } from "node:child_process";

type PluginCtx = {
    session: {
        get: (opts: { path: { id: string } }) => Promise<{ data?: { parentID?: string } }>;
        list: (opts?: { query?: Record<string, unknown> }) => Promise<unknown>;
        prompt: (opts: {
            path: { id: string };
            body: { parts: Array<{ type: "text"; text: string }> };
        }) => Promise<unknown>;
    };
    event: {
        subscribe: (cb: (event: { type: string; properties?: Record<string, unknown> }) => Promise<void> | void) => Promise<void> | void;
    };
};

// 插件 server 进程的 cwd 不一定是项目根，一律以 ctx.location.directory 为基准
let ROOT = process.cwd();
const SESSIONS = join(ROOT, ".harness/sessions");
const SENTINEL_PATH = join(SESSIONS, "sentinel-state.json");

// finalize 注入去重窗口：5 分钟内不重复注入（与 sentinel_set.py --cas 的秒数保持一致）
const FINALIZE_DEDUP_WINDOW_MS = 5 * 60 * 1000;
const FINALIZE_DEDUP_WINDOW_SEC = 300;
// preview 提示去重窗口：人工测试期间不应反复注入，30 分钟内只提示一次
const PREVIEW_HINT_WINDOW_SEC = 1800;

// 任务预算配置（时长/高风险上限）：sentinel.budget 持久化，跨重启累计
const BUDGET_CONFIG_PATH = join(ROOT, ".harness/configs/budgets.json");
const BUDGET_DEFAULTS = { maxDurationMinutes: 120, maxRiskEvents: 20 };

function loadBudgetConfig(): typeof BUDGET_DEFAULTS {
  try {
    const raw = JSON.parse(readFileSync(BUDGET_CONFIG_PATH, "utf-8"));
    return { ...BUDGET_DEFAULTS, ...raw };
  } catch {
    return BUDGET_DEFAULTS;
  }
}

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

// 任务预算超限判定（纯函数，导出便于测试）。返回 null=未超限，否则返回原因。
// 时长预算在人工测试阶段（manualGate=pending）冻结——等待人工是有意的暂停，不计时。
// usage 为会话级 token/cost 现算结果（GET /api/session 聚合字段求和，无则跳过对应检查）。
// 预算持久化在 sentinel，跨重启累计：rounds 内存计数重启清零后，这里是第二道硬上限。
export function checkBudgetTripped(
  sentinel: Record<string, unknown>,
  cfg = loadBudgetConfig(),
  usage?: { tokens: number; cost: number }
): string | null {
  const budget = (sentinel.budget as Record<string, unknown> | undefined) ?? {};
  const risk = Number(budget.riskEvents ?? 0);
  if (risk > cfg.maxRiskEvents) {
    return `高风险动作次数超限（${risk} 次 > 上限 ${cfg.maxRiskEvents} 次）`;
  }
  const startedAt = budget.startedAt as string | undefined;
  if (startedAt && sentinel.manualGate !== "pending") {
    const ms = Date.now() - new Date(startedAt).getTime();
    const elapsedMin = ms / 60000;
    if (!Number.isNaN(elapsedMin) && elapsedMin > cfg.maxDurationMinutes) {
      return `任务总时长超限（${Math.floor(elapsedMin)} 分钟 > 上限 ${cfg.maxDurationMinutes} 分钟）`;
    }
    // token 口径 = input + output + cache.read + cache.write（计费累加；
    // reasoning 是 output 子集不重复计）。免费模型 cost 恒为 0，
    // maxCostUsd<=0 表示不检查成本（付费模型可设正值启用）。
    if (usage && (cfg.maxTokens ?? 0) > 0 && usage.tokens > (cfg.maxTokens ?? 0)) {
      return `Token 预算超限（${usage.tokens} tokens > 上限 ${cfg.maxTokens}）`;
    }
    if (usage && (cfg.maxCostUsd ?? 0) > 0 && usage.cost > (cfg.maxCostUsd ?? 0)) {
      return `成本预算超限（$${usage.cost.toFixed(2)} > 上限 $${cfg.maxCostUsd}）`;
    }
  }
  return null;
}

// 会话级 usage 现算：opencode v2 的 /api/session 返回每会话聚合好的
// tokens {input, output, reasoning, cache} 与 cost（与 message 级累加逐字段一致，
// 无需遍历消息）。幂等重算，无状态；失败时调用方回退为仅检查时长/风险。
async function computeUsage(
  sessionApi: PluginCtx["session"],
  startedAtMs: number
): Promise<{ tokens: number; cost: number }> {
  // 注入的会话域按 SDK 版本可能有数组或 {data} 信封两种形状，运行时兼容
  const res = await sessionApi.list({
    query: { directory: ROOT },
  });
  const raw =
    (res as { data?: unknown })?.data ??
    (Array.isArray(res) ? res : (res as { data?: unknown[] })?.data ?? []);
  const sessions = (Array.isArray(raw) ? raw : []) as Array<{
    time?: { created?: number };
    tokens?: {
      input?: number;
      output?: number;
      reasoning?: number;
      cache?: { read?: number; write?: number };
    };
    cost?: number;
  }>;
  let tokens = 0;
  let cost = 0;
  for (const s of sessions) {
    const created = s.time?.created;
    if (!created || created < startedAtMs) continue;
    const t = s.tokens ?? {};
    tokens +=
      (t.input ?? 0) + (t.output ?? 0) + (t.cache?.read ?? 0) + (t.cache?.write ?? 0);
    cost += s.cost ?? 0;
  }
  return { tokens, cost };
}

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
  sessionApi: PluginCtx["session"],
  idleSessionID: string
): Promise<string> {
  try {
    const res = await sessionApi.get({ path: { id: idleSessionID } });
    const parentID = res?.data?.parentID;
    if (parentID) return parentID;
  } catch {
    // 无法解析父会话时回退到当前会话
  }
  return idleSessionID;
}

async function injectPrompt(
  sessionApi: PluginCtx["session"],
  sessionID: string,
  text: string
): Promise<void> {
  await sessionApi.prompt({
    path: { id: sessionID },
    body: { parts: [{ type: "text", text }] },
  });
}

async function GateFixLoop(ctx: PluginCtx) {
  const sessionApi = ctx.session;

  // 修正基准目录：server 进程 cwd 不一定是项目根
  ROOT = String((ctx as any)?.location?.directory || process.cwd());

  // V2：事件订阅经 ctx.event.subscribe 注册（V1 返回 event 钩子被静默忽略）
  await ctx.event.subscribe(async ({ event }) => {
      if (event.type !== "session.idle") return;
      const idleSessionID = (event.properties as { sessionID?: string } | undefined)?.sessionID;
      if (!idleSessionID) return;

      // 兜底 1：主会话和子会话都监听；有 parentID 注入父会话，否则注入当前会话
      const targetSessionID = await resolveTargetSession(sessionApi, idleSessionID);

      const sentinel = readSentinel();
      if (!sentinel) return;

      // 已完成 → 什么都不做
      if (sentinel.status === "completed") return;

      // ---- 分支 0：任务预算（时长/高风险/Token/成本）超限 → 单次通知转人工，停止自动流程 ----
      const startedAt = ((sentinel.budget as Record<string, unknown>)?.startedAt ??
        null) as string | null;
      let usage: { tokens: number; cost: number } | undefined;
      if (startedAt) {
        try {
          usage = await computeUsage(sessionApi, new Date(startedAt).getTime());
        } catch {
          // usage API 失败 → 跳过 Token/成本检查（fail-open），时长/风险检查仍生效
        }
      }
      const budgetReason = checkBudgetTripped(sentinel, undefined, usage);
      if (budgetReason) {
        if (sentinel.budgetNotifiedAt) return; // 已通知过，静默
        const script = join(ROOT, ".harness/scripts/sentinel_set.py");
        spawnSync(
          "python",
          [script, `budgetNotifiedAt="${new Date().toISOString()}"`],
          { cwd: ROOT, encoding: "utf-8", windowsHide: true }
        );
        await injectPrompt(
          sessionApi,
          targetSessionID,
          [
            "任务预算已耗尽，gate-fix-loop 停止自动流程：",
            budgetReason,
            "",
            "后续请人工评估任务状态：",
            "1. 继续任务：调整 .harness/configs/budgets.json 上限（时长/高风险/Token/成本）后手动重跑对应门禁；",
            "2. 终止任务：人工清理 sentinel 与 deliverables（不走自动 finalize）。",
          ].join("\n")
        );
        return;
      }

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
              sessionApi,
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
              sessionApi,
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
            sessionApi,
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
        const script = join(ROOT, ".harness/scripts/sentinel_set.py");
        const cas = spawnSync(
          "python",
          [
                script,
                "--cas",
                "previewHintAt",
                String(PREVIEW_HINT_WINDOW_SEC),
                `"${new Date().toISOString()}"`,
            ],
          { cwd: ROOT, encoding: "utf-8", windowsHide: true }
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
        await injectPrompt(sessionApi, targetSessionID, promptLines.join("\n"));
        return;
      }

      // ---- 分支 2：四态就绪且未完成 → 触发 finalize ----
      if (shouldTriggerFinalize(sentinel)) {
        // CAS 写去重时间戳：窗口内已被其他会话写入（exit 3）则跳过本次注入，防双注入
        const script = join(ROOT, ".harness/scripts/sentinel_set.py");
        const cas = spawnSync(
          "python",
          [
                script,
                "--cas",
                "finalizeRequestedAt",
                String(FINALIZE_DEDUP_WINDOW_SEC),
                `"${new Date().toISOString()}"`,
            ],
          { cwd: ROOT, encoding: "utf-8", windowsHide: true }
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
        await injectPrompt(sessionApi, targetSessionID, promptLines.join("\n"));
      }
  });
}

// opencode v2 插件契约：default 导出须为 { id, setup } 对象
export default {
  id: "gate-fix-loop",
  setup: GateFixLoop,
};
