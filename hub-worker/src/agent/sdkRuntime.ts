/**
 * The only module that touches the Claude Agent SDK (hub-architecture.md §6.1, §6.2).
 *
 * One long-lived `query()` in streaming-input mode per session, fed by an async queue. Locked
 * configuration: own CLAUDE_CONFIG_DIR, `settingSources: []`, empty cwd, minimal env, exactly
 * WebSearch + WebFetch as built-ins, every other built-in disallowed by name, `dontAsk`, our
 * in-process MCP server, and the gate wired as PreToolUse / PostToolUse hooks that block on
 * failure. Tests exercise `buildOptions` and `mapMessage`; no test runs the real CLI.
 */
import { createSdkMcpServer, query, tool, type Options, type SDKMessage, type SDKUserMessage, type HookCallback, type SessionStore } from "@anthropic-ai/claude-agent-sdk";
import type { AgentEvent, AgentRuntime, AgentSession, SessionSpec } from "./runtime.js";
import { MCP_SERVER, mcpName } from "./runtime.js";
import { normaliseResetsAt } from "./limits.js";

/** Built-ins removed by name (their definitions never reach the model). */
export const DISALLOWED_BUILTINS = [
  "Bash", "Read", "Write", "Edit", "NotebookEdit", "Glob", "Grep", "Agent", "Task", "Skill", "AskUserQuestion",
  "TodoWrite", "ToolSearch", "Monitor", "PowerShell", "LSP", "Workflow", "SendMessage", "SendUserMessage",
  "SendUserFile", "PushNotification", "RemoteTrigger", "ScheduleWakeup", "CronCreate", "CronDelete", "CronList",
  "EnterWorktree", "ExitWorktree", "EnterPlanMode", "ExitPlanMode", "ListMcpResourcesTool", "ReadMcpResourceTool",
  "ReadMcpResourceDirTool", "TaskCreate", "TaskGet", "TaskList", "TaskStop", "TaskUpdate",
];

export interface SdkEnv {
  claudeConfigDir: string;
  workDir: string;
  oauthToken: string;
  path: string;
  home: string;
  claudeBin?: string;
  sessionStore?: SessionStore;
}

class AsyncQueue<T> implements AsyncIterable<T> {
  private items: T[] = [];
  private waiters: Array<(r: IteratorResult<T>) => void> = [];
  private done = false;
  push(v: T): void {
    if (this.done) return;
    const w = this.waiters.shift();
    if (w) w({ value: v, done: false });
    else this.items.push(v);
  }
  end(): void {
    this.done = true;
    for (const w of this.waiters.splice(0)) w({ value: undefined as never, done: true });
  }
  [Symbol.asyncIterator](): AsyncIterator<T> {
    return {
      next: () => {
        if (this.items.length) return Promise.resolve({ value: this.items.shift()!, done: false });
        if (this.done) return Promise.resolve({ value: undefined as never, done: true });
        return new Promise((r) => this.waiters.push(r));
      },
    };
  }
}

/** The locked SDK options for a session spec. Pure, so it is unit-tested. */
export function buildOptions(spec: SessionSpec, env: SdkEnv, mcpServer: unknown): Options {
  const pre: HookCallback = async (input) => {
    const i = input as { hook_event_name: string; tool_name: string; tool_input: unknown; tool_use_id: string };
    if (i.hook_event_name !== "PreToolUse") return {};
    const d = spec.gate.preToolUse(i.tool_name, i.tool_input, i.tool_use_id);
    if (d.allow) return {};
    return { hookSpecificOutput: { hookEventName: "PreToolUse", permissionDecision: "deny", permissionDecisionReason: d.reason ?? "not allowed" } };
  };
  const post: HookCallback = async (input) => {
    const i = input as { hook_event_name: string; tool_name: string; tool_input: unknown; tool_response: unknown; tool_use_id: string };
    if (i.hook_event_name === "PostToolUse") spec.gate.postToolUse(i.tool_name, i.tool_input, i.tool_response, i.tool_use_id);
    return {};
  };
  const opts: Options = {
    systemPrompt: spec.systemPrompt,
    model: spec.model,
    effort: spec.effort,
    settingSources: [],
    cwd: env.workDir,
    env: {
      PATH: env.path,
      HOME: env.home,
      CLAUDE_CONFIG_DIR: env.claudeConfigDir,
      CLAUDE_CODE_OAUTH_TOKEN: env.oauthToken,
      CLAUDE_WATCH_INTERNAL: "1",
      CLAUDE_AGENT_SDK_CLIENT_APP: "ledgerline-worker/0.1",
      DISABLE_AUTOUPDATER: "1",
      DISABLE_TELEMETRY: "1",
    },
    tools: [...spec.builtinTools],
    disallowedTools: [...DISALLOWED_BUILTINS],
    allowedTools: [...spec.builtinTools, ...spec.tools.map((t) => mcpName(t.name))],
    permissionMode: "dontAsk",
    mcpServers: { [MCP_SERVER]: mcpServer as never },
    strictMcpConfig: true,
    hooks: {
      PreToolUse: [{ hooks: [pre], onFailure: "block" }],
      PostToolUse: [{ hooks: [post] }],
    },
    maxTurns: spec.maxTurns,
    persistSession: spec.persist,
    skills: [],
    plugins: [],
  };
  if (spec.maxBudgetUsd) opts.maxBudgetUsd = spec.maxBudgetUsd;
  if (spec.resume) opts.resume = spec.resume;
  if (spec.persist && env.sessionStore) opts.sessionStore = env.sessionStore;
  if (env.claudeBin) opts.pathToClaudeCodeExecutable = env.claudeBin;
  return opts;
}

function contentBlocks(m: { message?: { content?: unknown } }): Array<Record<string, any>> {
  const c = m.message?.content;
  return Array.isArray(c) ? (c as Array<Record<string, any>>) : [];
}

function toolResultText(content: unknown): string {
  if (typeof content === "string") return content;
  if (Array.isArray(content)) return content.map((b) => (b && typeof b === "object" && typeof (b as any).text === "string" ? (b as any).text : "")).join("\n");
  return "";
}

/** Maps one SDK message onto zero or more worker events. Pure; unit-tested with synthetic messages. */
export function mapMessage(m: SDKMessage): AgentEvent[] {
  const out: AgentEvent[] = [];
  const any = m as any;
  switch (m.type) {
    case "system":
      if (any.subtype === "init") {
        out.push({ type: "init", sessionId: any.session_id, tools: any.tools ?? [], mcpServers: any.mcp_servers ?? [], permissionMode: any.permissionMode, cwd: any.cwd, model: any.model });
      } else if (any.subtype === "compact_boundary") {
        out.push({ type: "compact", preTokens: any.compact_metadata?.pre_tokens ?? 0 });
      } else if (any.subtype === "api_retry") {
        if (any.usage_limit) out.push({ type: "rate_limit", status: "rejected", resetsAt: normaliseResetsAt(any.usage_limit.resets_at), rateLimitType: any.usage_limit.rate_limit_type });
        else if (any.error === "authentication_failed" || any.error === "rate_limit" || any.error === "billing_error") out.push({ type: "api_error", error: any.error });
      }
      break;
    case "assistant":
      if (any.parent_tool_use_id) break; // no subagents exist; ignore defensively
      if (any.error) out.push({ type: "api_error", error: String(any.error) });
      for (const b of contentBlocks(any)) {
        if (b.type === "tool_use") out.push({ type: "tool_use", id: b.id, name: b.name, input: b.input });
        else if (b.type === "text" && typeof b.text === "string") out.push({ type: "text", text: b.text });
      }
      break;
    case "user":
      for (const b of contentBlocks(any)) {
        if (b.type === "tool_result") out.push({ type: "tool_result", toolUseId: b.tool_use_id, text: toolResultText(b.content), isError: !!b.is_error });
      }
      break;
    case "result": {
      const usage = any.usage ?? {};
      const inputTokens = Number(usage.input_tokens ?? 0);
      out.push({
        type: "result",
        uuids: any.user_message_uuids ?? (any.user_message_uuid ? [any.user_message_uuid] : []),
        isError: !!any.is_error,
        subtype: any.subtype,
        text: typeof any.result === "string" ? any.result : "",
        errors: Array.isArray(any.errors) ? any.errors.map(String) : [],
        costUsd: Number(any.total_cost_usd ?? 0),
        inputTokens,
        outputTokens: Number(usage.output_tokens ?? 0),
        contextTokens: inputTokens + Number(usage.cache_read_input_tokens ?? 0) + Number(usage.cache_creation_input_tokens ?? 0),
        sessionId: any.session_id,
      });
      break;
    }
    case "rate_limit_event": {
      const info = any.rate_limit_info ?? {};
      out.push({ type: "rate_limit", status: info.status, resetsAt: normaliseResetsAt(info.resetsAt), rateLimitType: info.rateLimitType });
      break;
    }
    default:
      break;
  }
  return out;
}

class SdkSession implements AgentSession {
  private input = new AsyncQueue<SDKUserMessage>();
  private q: ReturnType<typeof query>;
  private sessionId = "";

  constructor(spec: SessionSpec, env: SdkEnv) {
    const server = createSdkMcpServer({
      name: MCP_SERVER,
      version: "1.0.0",
      tools: spec.tools.map((t) =>
        tool(t.name, t.description, t.shape, async (args: unknown) => {
          const r = await t.handler(args);
          return { content: [{ type: "text" as const, text: r.text }], isError: r.isError };
        }),
      ),
    });
    this.q = query({ prompt: this.input, options: buildOptions(spec, env, server) });
  }

  send(msg: { uuid: string; text: string }): void {
    this.input.push({
      type: "user",
      message: { role: "user", content: msg.text },
      parent_tool_use_id: null,
      uuid: msg.uuid as SDKUserMessage["uuid"],
      session_id: this.sessionId,
    } as SDKUserMessage);
  }

  async *events(): AsyncIterable<AgentEvent> {
    try {
      for await (const m of this.q) {
        for (const e of mapMessage(m)) {
          if (e.type === "init") this.sessionId = e.sessionId;
          yield e;
        }
      }
      yield { type: "closed" };
    } catch (e) {
      yield { type: "closed", error: (e as Error)?.message ?? String(e) };
    }
  }

  async interrupt(): Promise<void> {
    await this.q.interrupt();
  }

  close(): void {
    this.input.end();
    try {
      this.q.close();
    } catch {
      /* already closed */
    }
  }
}

export class SdkRuntime implements AgentRuntime {
  readonly name = "claude-agent-sdk";
  constructor(private env: SdkEnv) {}
  open(spec: SessionSpec): AgentSession {
    return new SdkSession(spec, this.env);
  }
}
