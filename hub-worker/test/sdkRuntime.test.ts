import { test } from "node:test";
import assert from "node:assert/strict";
import { buildOptions, mapMessage, DISALLOWED_BUILTINS } from "../src/agent/sdkRuntime.js";
import { isUsageLimitText, isAuthText, normaliseResetsAt } from "../src/agent/limits.js";
import { ToolGateImpl } from "../src/agent/gate.js";
import { TurnRef } from "../src/agent/turn.js";
import { TOOL_NAMES } from "../src/agent/tools.js";
import type { SessionSpec, ToolDef } from "../src/agent/runtime.js";

function spec(over: Partial<SessionSpec> = {}): SessionSpec {
  const turns = new TurnRef();
  const tools: ToolDef[] = TOOL_NAMES.map((name) => ({ name, description: name, shape: {}, handler: async () => ({ text: "{}" }) }));
  return {
    kind: "main",
    systemPrompt: "rules",
    model: "opus",
    effort: "low",
    persist: true,
    tools,
    gate: new ToolGateImpl(turns, [...TOOL_NAMES], { webSearchesPerTurn: 3, maxToolRounds: 8 }),
    builtinTools: ["WebSearch", "WebFetch"],
    maxTurns: 10,
    maxBudgetUsd: 5,
    ...over,
  };
}

const env = { claudeConfigDir: "/x/claude", workDir: "/x/work", oauthToken: "tok", path: "/usr/bin", home: "/Users/test" };

test("buildOptions: locked configuration (§6.2)", () => {
  const store = { append: async () => {}, load: async () => null };
  const o = buildOptions(spec({ resume: "sess-1" }), { ...env, sessionStore: store }, { type: "sdk" });
  assert.deepEqual(o.settingSources, []);
  assert.equal(o.cwd, "/x/work");
  assert.deepEqual(o.tools, ["WebSearch", "WebFetch"]);
  assert.equal(o.permissionMode, "dontAsk");
  assert.ok(DISALLOWED_BUILTINS.every((t) => o.disallowedTools!.includes(t)));
  assert.ok(!o.disallowedTools!.includes("WebSearch"));
  assert.deepEqual(o.allowedTools, ["WebSearch", "WebFetch", ...TOOL_NAMES.map((n) => `mcp__ledger__${n}`)]);
  // env REPLACES the environment: only what we pass.
  assert.deepEqual(Object.keys(o.env!).sort(), ["CLAUDE_AGENT_SDK_CLIENT_APP", "CLAUDE_CODE_OAUTH_TOKEN", "CLAUDE_CONFIG_DIR", "CLAUDE_WATCH_INTERNAL", "DISABLE_AUTOUPDATER", "DISABLE_TELEMETRY", "HOME", "PATH"]);
  assert.equal(o.env!.CLAUDE_CONFIG_DIR, "/x/claude");
  assert.equal(o.resume, "sess-1");
  assert.equal(o.sessionStore, store);
  assert.equal(o.persistSession, true);
  assert.equal(o.maxBudgetUsd, 5);
  assert.equal(o.strictMcpConfig, true);
  assert.equal(o.hooks!.PreToolUse![0].onFailure, "block");
  const job = buildOptions(spec({ kind: "job", persist: false }), { ...env, sessionStore: store }, {});
  assert.equal(job.persistSession, false);
  assert.equal(job.sessionStore, undefined, "jobs persist nothing");
});

test("buildOptions: hooks route through the gate", async () => {
  const s = spec();
  const o = buildOptions(s, env, {});
  const pre = o.hooks!.PreToolUse![0].hooks[0];
  const denied: any = await pre({ hook_event_name: "PreToolUse", tool_name: "Bash", tool_input: {}, tool_use_id: "t" } as any, "t", { signal: new AbortController().signal });
  assert.equal(denied.hookSpecificOutput.permissionDecision, "deny");
});

test("mapMessage: init, tool use/result, result, rate limits, compaction, errors", () => {
  assert.deepEqual(mapMessage({ type: "system", subtype: "init", session_id: "s", tools: ["WebSearch"], mcp_servers: [], permissionMode: "dontAsk", cwd: "/w", model: "opus" } as any)[0], {
    type: "init", sessionId: "s", tools: ["WebSearch"], mcpServers: [], permissionMode: "dontAsk", cwd: "/w", model: "opus",
  });
  const a = mapMessage({ type: "assistant", parent_tool_use_id: null, message: { content: [{ type: "text", text: "hi" }, { type: "tool_use", id: "tu", name: "WebSearch", input: { query: "q" } }] } } as any);
  assert.deepEqual(a.map((e) => e.type), ["text", "tool_use"]);
  const u = mapMessage({ type: "user", message: { content: [{ type: "tool_result", tool_use_id: "tu", content: [{ type: "text", text: "res" }], is_error: false }] } } as any);
  assert.deepEqual(u[0], { type: "tool_result", toolUseId: "tu", text: "res", isError: false });
  const r = mapMessage({ type: "result", subtype: "success", is_error: false, result: "", user_message_uuids: ["m1"], total_cost_usd: 0.02, usage: { input_tokens: 10, output_tokens: 5, cache_read_input_tokens: 100, cache_creation_input_tokens: 0 }, session_id: "s" } as any)[0] as any;
  assert.deepEqual([r.uuids, r.contextTokens, r.costUsd], [["m1"], 110, 0.02]);
  const rl = mapMessage({ type: "rate_limit_event", rate_limit_info: { status: "rejected", resetsAt: 1767000000, rateLimitType: "five_hour" } } as any)[0] as any;
  assert.equal(rl.resetsAt, 1767000000_000);
  assert.equal((mapMessage({ type: "system", subtype: "compact_boundary", compact_metadata: { trigger: "auto", pre_tokens: 150000 } } as any)[0] as any).preTokens, 150000);
  assert.equal((mapMessage({ type: "assistant", parent_tool_use_id: null, error: "authentication_failed", message: { content: [] } } as any)[0] as any).error, "authentication_failed");
  assert.equal((mapMessage({ type: "system", subtype: "api_retry", usage_limit: { resets_at: 1767000000 } } as any)[0] as any).status, "rejected");
});

test("usage-limit and auth detection from error text", () => {
  assert.ok(isUsageLimitText("You've hit your limit · resets 4:30pm"));
  assert.ok(isUsageLimitText("You've reached your usage limit"));
  assert.ok(!isUsageLimitText("Tool failed"));
  assert.ok(isAuthText("OAuth token has expired. Please run /login"));
  assert.equal(normaliseResetsAt(1767000000), 1767000000000);
  assert.equal(normaliseResetsAt(undefined), undefined);
});
