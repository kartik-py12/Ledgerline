/**
 * The seam between the worker and the Claude Agent SDK. The supervisor only sees these types;
 * sdkRuntime.ts maps the SDK's streaming `query()` onto them and test/fakes/fakeRuntime.ts
 * replays scripted turns, calling the same tool host and gate the SDK would call.
 */
import type { z } from "zod";

export type EffortLevel = "low" | "medium" | "high" | "xhigh" | "max";

/** MCP server name; tool names become `mcp__ledger__<name>`. */
export const MCP_SERVER = "ledger";
export const mcpName = (tool: string) => `mcp__${MCP_SERVER}__${tool}`;

export interface ToolResult {
  /** Text the model sees (JSON for our tools). */
  text: string;
  isError?: boolean;
}

export interface ToolDef {
  name: string;
  description: string;
  /** zod raw shape, as `tool()` in the SDK expects. */
  shape: z.ZodRawShape;
  handler: (args: any) => Promise<ToolResult>;
}

/** A hook decision for one tool call (PreToolUse). */
export interface GateDecision {
  allow: boolean;
  reason?: string;
}

/** What the runtime must consult before and after every tool call (wired as SDK hooks). */
export interface ToolGate {
  preToolUse(toolName: string, input: unknown, toolUseId: string): GateDecision;
  postToolUse(toolName: string, input: unknown, response: unknown, toolUseId: string): void;
}

export interface SessionSpec {
  /** main: the assistant. job: scheduled cards. reader: one payment text, one tool. */
  kind: "main" | "job" | "reader";
  systemPrompt: string;
  model: string;
  effort: EffortLevel;
  /** Resume this session id from the session store (main session only). */
  resume?: string;
  /** false for scheduled jobs (§6.8): nothing is persisted. */
  persist: boolean;
  tools: ToolDef[];
  gate: ToolGate;
  /** Built-in tools to expose: exactly ["WebSearch","WebFetch"] for the assistant, none for the reader. */
  builtinTools: string[];
  maxTurns: number;
  maxBudgetUsd?: number;
}

export type AgentEvent =
  | { type: "init"; sessionId: string; tools: string[]; mcpServers: Array<{ name: string; status: string }>; permissionMode: string; cwd: string; model: string }
  | { type: "tool_use"; id: string; name: string; input: unknown }
  | { type: "tool_result"; toolUseId: string; text: string; isError: boolean }
  | { type: "text"; text: string }
  | {
      type: "result";
      uuids: string[];
      isError: boolean;
      subtype: string;
      text: string;
      errors: string[];
      /** Cumulative estimate for this query() (latest wins). */
      costUsd: number;
      inputTokens: number;
      outputTokens: number;
      /** Context size of the turn (input + cache read + cache creation). */
      contextTokens: number;
      sessionId: string;
    }
  | { type: "rate_limit"; status: "allowed" | "allowed_warning" | "rejected"; resetsAt?: number; rateLimitType?: string }
  | { type: "api_error"; error: string }
  | { type: "compact"; preTokens: number }
  | { type: "closed"; error?: string };

export interface AgentSession {
  /** Pushes one user message into the streaming input. */
  send(msg: { uuid: string; text: string }): void;
  events(): AsyncIterable<AgentEvent>;
  interrupt(): Promise<void>;
  close(): void;
}

export interface AgentRuntime {
  readonly name: string;
  open(spec: SessionSpec): AgentSession;
}
