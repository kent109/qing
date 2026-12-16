// .opencode/plugins/hook-probe/index.ts

// 【临时探针插件 — 验证期使用，验证完成后删除】
// 记录 V2 钩子的真实 event 形状到 .harness/logs/hook-probe.log，
// 用于核对各门禁插件对 event.tool/event.input/output 载体的假设。

// @ts-ignore - 项目未安装 @types/node
import { appendFileSync, mkdirSync } from "node:fs";
// @ts-ignore - 同上
import { join } from "node:path";

// 插件 server 进程的 cwd 不一定是项目根，一律以 ctx.location.directory 为基准
let ROOT = process.cwd();

function rec(tag: string, data: unknown): void {
    try {
        mkdirSync(join(ROOT, ".harness", "logs"), { recursive: true });
        appendFileSync(
            join(ROOT, ".harness", "logs", "hook-probe.log"),
            `[${new Date().toISOString()}] ${tag} ${safeJson(data)}\n`
        );
    } catch {
        // 探针自身绝不影响主流程
    }
}

function safeJson(data: unknown): string {
    try {
        return JSON.stringify(data, (_k, v) =>
            typeof v === "string" && v.length > 160 ? v.slice(0, 160) + "..." : v
        );
    } catch {
        return String(data);
    }
}

export default {
    id: "hook-probe",
    async setup(ctx: any) {
        ROOT = String(ctx?.location?.directory || process.cwd());
        rec("setup", {
            cwd: process.cwd(),
            root: ROOT,
            location: ctx?.location,
            hasToolHook: typeof ctx?.tool?.hook,
            hasEventSubscribe: typeof ctx?.event?.subscribe,
            hasSessionHook: typeof ctx?.session?.hook,
        });
        await ctx.tool.hook("execute.before", (event: any) =>
            rec("tool.before", {
                tool: event?.tool,
                eventKeys: Object.keys(event ?? {}),
                inputKeys: Object.keys(event?.input ?? {}),
                sessionID: event?.sessionID,
            })
        );
        await ctx.tool.hook("execute.after", (event: any) =>
            rec("tool.after", {
                tool: event?.tool,
                eventKeys: Object.keys(event ?? {}),
            })
        );
        if (typeof ctx?.event?.subscribe === "function") {
            await ctx.event.subscribe((event: any) => {
                if (String(event?.type ?? "").includes("idle")) rec("event.idle", event);
            });
        }
        if (typeof ctx?.session?.hook === "function") {
            await ctx.session.hook("context", (event: any) =>
                rec("session.context", {
                    eventKeys: Object.keys(event ?? {}),
                    systemLen: Array.isArray(event?.system) ? event.system.length : null,
                })
            );
            await ctx.session.hook("compaction", (event: any) =>
                rec("session.compaction", { eventKeys: Object.keys(event ?? {}) })
            );
        }
        if (typeof ctx?.permission?.hook === "function") {
            await ctx.permission.hook("evaluate", (event: any) =>
                rec("permission.evaluate", {
                    eventKeys: Object.keys(event ?? {}),
                    action: event?.action,
                    resource: event?.resource,
                    sessionID: event?.sessionID,
                    agent: event?.agent,
                })
            );
        } else {
            rec("permission.hook", { available: false, keys: Object.keys(ctx ?? {}) });
        }
    },
};
