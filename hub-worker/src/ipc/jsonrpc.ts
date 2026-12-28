/**
 * Minimal JSON-RPC 2.0 peer over a Transport. Both sides can send requests and notifications.
 * Requests time out; unknown methods get -32601; handler errors become JSON-RPC errors with an
 * application `data.code` (e.g. "unsupported", "version_mismatch").
 */
import type { Transport } from "./transport.js";

export interface RpcError {
  code: number;
  message: string;
  data?: { code?: string; [k: string]: unknown };
}

export class RpcFailure extends Error {
  constructor(public rpc: RpcError) {
    super(rpc.message);
  }
}

export const RPC_PARSE_ERROR = -32700;
export const RPC_INVALID_REQUEST = -32600;
export const RPC_METHOD_NOT_FOUND = -32601;
export const RPC_INVALID_PARAMS = -32602;
export const RPC_INTERNAL = -32603;
/** Application error (data.code carries the Ledgerline code). */
export const RPC_APP_ERROR = -32000;

export class AppError extends Error {
  constructor(public code: string, message?: string, public extra?: Record<string, unknown>) {
    super(message ?? code);
  }
}

type Handler = (params: any) => unknown | Promise<unknown>;

interface Pending {
  resolve: (v: unknown) => void;
  reject: (e: Error) => void;
  timer: NodeJS.Timeout;
}

export class RpcPeer {
  private nextId = 1;
  private pending = new Map<number | string, Pending>();
  private handlers = new Map<string, Handler>();
  private notifyHandlers = new Map<string, Handler>();
  private closed = false;

  constructor(private t: Transport, private defaultTimeoutMs = 15_000) {
    t.onMessage((m) => void this.onMessage(m));
    t.onClose(() => {
      this.closed = true;
      for (const [, p] of this.pending) {
        clearTimeout(p.timer);
        p.reject(new Error("transport closed"));
      }
      this.pending.clear();
    });
  }

  /** Registers a handler for requests (and notifications) of `method`. */
  handle(method: string, fn: Handler): void {
    this.handlers.set(method, fn);
  }

  /** Registers a handler for notifications only. */
  onNotify(method: string, fn: Handler): void {
    this.notifyHandlers.set(method, fn);
  }

  request<T = unknown>(method: string, params?: unknown, timeoutMs = this.defaultTimeoutMs): Promise<T> {
    if (this.closed) return Promise.reject(new Error("transport closed"));
    const id = this.nextId++;
    return new Promise<T>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`rpc ${method} timed out`));
      }, timeoutMs);
      timer.unref?.();
      this.pending.set(id, { resolve: resolve as (v: unknown) => void, reject, timer });
      this.t.send({ jsonrpc: "2.0", id, method, params });
    });
  }

  notify(method: string, params?: unknown): void {
    if (this.closed) return;
    this.t.send({ jsonrpc: "2.0", method, params });
  }

  private async onMessage(m: unknown): Promise<void> {
    if (!m || typeof m !== "object" || (m as { jsonrpc?: unknown }).jsonrpc !== "2.0") {
      // Not ours. Answer only things that look like a request so the hub sees the mistake.
      const id = (m as { id?: unknown } | null)?.id;
      if (typeof id === "number" || typeof id === "string") this.t.send({ jsonrpc: "2.0", id, error: { code: RPC_INVALID_REQUEST, message: "expected JSON-RPC 2.0" } });
      return;
    }
    const msg = m as { id?: number | string; method?: string; params?: unknown; result?: unknown; error?: RpcError };
    if (msg.method === undefined) {
      // response
      if (msg.id === undefined) return;
      const p = this.pending.get(msg.id);
      if (!p) return;
      this.pending.delete(msg.id);
      clearTimeout(p.timer);
      if (msg.error) p.reject(new RpcFailure(msg.error));
      else p.resolve(msg.result);
      return;
    }
    const isRequest = msg.id !== undefined && msg.id !== null;
    const h = (isRequest ? undefined : this.notifyHandlers.get(msg.method)) ?? this.handlers.get(msg.method);
    if (!h) {
      if (isRequest) this.t.send({ jsonrpc: "2.0", id: msg.id, error: { code: RPC_METHOD_NOT_FOUND, message: `unknown method ${msg.method}`, data: { code: "unsupported" } } });
      return;
    }
    try {
      const result = await h(msg.params);
      if (isRequest) this.t.send({ jsonrpc: "2.0", id: msg.id, result: result ?? null });
    } catch (e) {
      if (!isRequest) return;
      const err: RpcError =
        e instanceof AppError
          ? { code: RPC_APP_ERROR, message: e.message, data: { code: e.code, ...(e.extra ?? {}) } }
          : { code: RPC_INTERNAL, message: (e as Error)?.message || "internal error" };
      this.t.send({ jsonrpc: "2.0", id: msg.id, error: err });
    }
  }
}
