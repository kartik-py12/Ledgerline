/**
 * A scripted stand-in for the Claude Agent SDK. It honours the same contract the SDK runtime
 * does: every tool call goes through the gate's PreToolUse first (denied calls never run),
 * our MCP tools run through their zod shapes, WebSearch/WebFetch hit a fake web provider, and
 * PostToolUse sees the response. No network, no model.
 */
import type { AgentEvent, AgentRuntime, AgentSession, SessionSpec, ToolResult } from "../../src/agent/runtime.js";
import { mcpName } from "../../src/agent/runtime.js";
import { invokeTool } from "../../src/agent/tools.js";

export class Interrupted extends Error {}

export interface FakeWeb {
  results: Record<string, Array<{ title: string; url: string; snippet: string }>>;
  pages: Record<string, string>;
  searched: string[];
  fetched: string[];
}

export function fakeWeb(): FakeWeb {
  return { results: {}, pages: {}, searched: [], fetched: [] };
}

export interface TurnCtx {
  text: string;
  uuid: string;
  spec: SessionSpec;
  call(name: string, input?: unknown): Promise<ToolResult & { denied?: boolean }>;
  /** Calls one of our MCP tools by short name and parses its JSON. */
  ledger<T = any>(tool: string, input?: unknown): Promise<T>;
  respond(card: unknown): Promise<ToolResult>;
  emit(ev: AgentEvent): void;
  /** Override the result event of this turn. */
  result: Partial<Extract<AgentEvent, { type: "result" }>>;
}

export type Script = (c: TurnCtx) => Promise<void>;

export interface FakeOptions {
  extraInitTools?: string[];
  web?: FakeWeb;
  /** Context tokens reported per result (cumulative growth simulates a long session). */
  contextPerTurn?: number;
  /** Opening an earlier conversation fails, as when its files are gone. */
  resumeFails?: "closed" | "result";
  costPerTurn?: number;
}

export class FakeRuntime implements AgentRuntime {
  readonly name = "fake";
  readonly opened: SessionSpec[] = [];
  readonly sent: Array<{ kind: string; text: string; uuid: string }> = [];
  readonly sessions: FakeSession[] = [];
  private scripts: Script[] = [];
  fallback: Script = async (c) => {
    const plan = await c.ledger("plan_current");
    await c.respond({ speech: "Nothing to report.", display: { title: "Plan", lines: [], numbers: [] }, followUp: null, sources: [], proposals: [] });
    void plan;
  };
  readonly web: FakeWeb;
  interrupts = 0;

  constructor(public opts: FakeOptions = {}) {
    this.web = opts.web ?? fakeWeb();
  }

  /** Queue scripts; each user message consumes one (or the fallback). */
  script(...s: Script[]): this {
    this.scripts.push(...s);
    return this;
  }

  nextScript(): Script {
    return this.scripts.shift() ?? this.fallback;
  }

  open(spec: SessionSpec): AgentSession {
    this.opened.push(spec);
    const s = new FakeSession(this, spec);
    this.sessions.push(s);
    return s;
  }
}

export class FakeSession implements AgentSession {
  private queue: AgentEvent[] = [];
  private waiters: Array<() => void> = [];
  private closed = false;
  private initSent = false;
  private aborted = false;
  private seq = 0;
  private cost = 0;
  private context = 0;
  readonly sessionId: string;

  constructor(private rt: FakeRuntime, readonly spec: SessionSpec) {
    this.sessionId = spec.resume ?? `sess-${rt.sessions.length + 1}`;
  }

  private push(ev: AgentEvent): void {
    if (this.closed && ev.type !== "closed") return;
    this.queue.push(ev);
    for (const w of this.waiters.splice(0)) w();
  }

  send(msg: { uuid: string; text: string }): void {
    this.rt.sent.push({ kind: this.spec.kind, text: msg.text, uuid: msg.uuid });
    void this.run(msg);
  }

  private async run(msg: { uuid: string; text: string }): Promise<void> {
    await Promise.resolve();
    const lost = "No conversation found with session ID";
    if (this.spec.resume && this.rt.opts.resumeFails === "closed") return this.crash(lost);
    if (this.spec.resume && this.rt.opts.resumeFails === "result") {
      // What the CLI really sends: an error result that names no message, and no init before it.
      return this.push({ type: "result", uuids: [], isError: true, subtype: "error_during_execution", text: "", errors: [lost], costUsd: 0, inputTokens: 0, outputTokens: 0, contextTokens: 0, sessionId: this.sessionId });
    }
    if (!this.initSent) {
      this.initSent = true;
      const tools = [...this.spec.builtinTools, ...this.spec.tools.map((t) => mcpName(t.name)), ...(this.rt.opts.extraInitTools ?? [])];
      this.push({ type: "init", sessionId: this.sessionId, tools, mcpServers: [{ name: "ledger", status: "connected" }], permissionMode: "dontAsk", cwd: "/empty", model: this.spec.model });
      await Promise.resolve();
    }
    this.aborted = false;
    const script = this.rt.nextScript();
    const ctx: TurnCtx = {
      text: msg.text,
      uuid: msg.uuid,
      spec: this.spec,
      result: {},
      emit: (ev) => this.push(ev),
      call: (name, input = {}) => this.call(name, input),
      ledger: async (tool, input = {}) => {
        const r = await this.call(mcpName(tool), input);
        try {
          return JSON.parse(r.text);
        } catch {
          return { denied: true, error: r.text };
        }
      },
      respond: (card) => this.call(mcpName("respond"), card),
    };
    let interrupted = false;
    try {
      await script(ctx);
    } catch (e) {
      interrupted = true; // Interrupted, or a script bug: either way the turn ends in an error result
      if (!(e instanceof Interrupted)) ctx.result = { ...ctx.result, errors: [String((e as Error)?.message ?? e)] };
    }
    this.cost += this.rt.opts.costPerTurn ?? 0.01;
    this.context += this.rt.opts.contextPerTurn ?? 5000;
    this.push({
      type: "result",
      uuids: [msg.uuid],
      isError: interrupted,
      subtype: interrupted ? "error_during_execution" : "success",
      text: "",
      errors: [],
      costUsd: this.cost,
      inputTokens: 1000,
      outputTokens: 200,
      contextTokens: this.context,
      sessionId: this.sessionId,
      ...ctx.result,
    });
  }

  private async call(name: string, input: unknown): Promise<ToolResult & { denied?: boolean }> {
    if (this.aborted || this.closed) throw new Interrupted();
    await new Promise((r) => setImmediate(r));
    if (this.aborted || this.closed) throw new Interrupted();
    const id = `toolu_${++this.seq}`;
    this.push({ type: "tool_use", id, name, input });
    const d = this.spec.gate.preToolUse(name, input, id);
    if (!d.allow) {
      const r = { text: `denied: ${d.reason}`, isError: true, denied: true };
      this.push({ type: "tool_result", toolUseId: id, text: r.text, isError: true });
      return r;
    }
    let result: ToolResult;
    let response: unknown;
    if (name === "WebSearch") {
      const q = String((input as { query?: unknown }).query ?? "");
      this.rt.web.searched.push(q);
      const hits = this.rt.web.results[q] ?? [];
      response = { query: q, results: hits };
      result = { text: JSON.stringify(response) };
    } else if (name === "WebFetch") {
      const url = String((input as { url?: unknown }).url ?? "");
      this.rt.web.fetched.push(url);
      const page = this.rt.web.pages[url] ?? "404";
      response = page;
      result = { text: page };
    } else {
      const def = this.spec.tools.find((t) => mcpName(t.name) === name);
      if (!def) {
        result = { text: `No such tool ${name}`, isError: true };
        response = result.text;
      } else {
        result = await invokeTool(def, input);
        response = [{ type: "text", text: result.text }];
      }
    }
    this.spec.gate.postToolUse(name, input, response, id);
    this.push({ type: "tool_result", toolUseId: id, text: result.text, isError: !!result.isError });
    return result;
  }

  async *events(): AsyncIterable<AgentEvent> {
    while (true) {
      while (this.queue.length) {
        const ev = this.queue.shift()!;
        yield ev;
        if (ev.type === "closed") return;
      }
      if (this.closed) return;
      await new Promise<void>((r) => this.waiters.push(r));
    }
  }

  async interrupt(): Promise<void> {
    this.rt.interrupts++;
    this.aborted = true;
  }

  close(): void {
    if (this.closed) return;
    this.push({ type: "closed" });
    this.closed = true;
  }

  /** Simulates the CLI process dying. */
  crash(error: string): void {
    this.push({ type: "closed", error });
    this.closed = true;
  }
}
