/**
 * Byte-agnostic message transports between the hub and this worker.
 * - NodeIpcTransport: the hub forks us with an IPC channel (`child_process.fork`), the default.
 * - StdioTransport: newline-delimited JSON on stdin/stdout, for running by hand or under a
 *   supervisor that doesn't use Node IPC.
 * - memoryPair: two linked ends for tests.
 */
import { createInterface } from "node:readline";

export interface Transport {
  send(msg: unknown): void;
  onMessage(fn: (msg: unknown) => void): void;
  onClose(fn: () => void): void;
  close(): void;
}

export class NodeIpcTransport implements Transport {
  private closeFns: Array<() => void> = [];
  constructor(private proc: NodeJS.Process = process) {
    if (typeof proc.send !== "function") throw new Error("No IPC channel: start the worker from the hub (child_process.fork).");
    proc.on("disconnect", () => this.closeFns.forEach((f) => f()));
  }
  send(msg: unknown): void {
    if (this.proc.connected) this.proc.send!(msg as object);
  }
  onMessage(fn: (msg: unknown) => void): void {
    this.proc.on("message", (m) => fn(m));
  }
  onClose(fn: () => void): void {
    this.closeFns.push(fn);
  }
  close(): void {
    if (this.proc.connected) this.proc.disconnect?.();
  }
}

export class StdioTransport implements Transport {
  private closeFns: Array<() => void> = [];
  private msgFns: Array<(m: unknown) => void> = [];
  constructor(private input: NodeJS.ReadableStream = process.stdin, private output: NodeJS.WritableStream = process.stdout) {
    const rl = createInterface({ input });
    rl.on("line", (line) => {
      const t = line.trim();
      if (!t) return;
      let m: unknown;
      try {
        m = JSON.parse(t);
      } catch {
        return; // not JSON-RPC; ignored (the peer answers parse errors only for objects)
      }
      this.msgFns.forEach((f) => f(m));
    });
    rl.on("close", () => this.closeFns.forEach((f) => f()));
  }
  send(msg: unknown): void {
    this.output.write(JSON.stringify(msg) + "\n");
  }
  onMessage(fn: (msg: unknown) => void): void {
    this.msgFns.push(fn);
  }
  onClose(fn: () => void): void {
    this.closeFns.push(fn);
  }
  close(): void {
    this.closeFns.forEach((f) => f());
  }
}

/** Two connected in-memory ends. Delivery is async (microtask) like a real channel. */
export function memoryPair(): [Transport, Transport] {
  const mk = () => ({ msg: [] as Array<(m: unknown) => void>, close: [] as Array<() => void>, closed: false });
  const a = mk();
  const b = mk();
  const end = (self: ReturnType<typeof mk>, other: ReturnType<typeof mk>): Transport => ({
    send(m) {
      if (self.closed) return;
      const copy = JSON.parse(JSON.stringify(m)); // structured like IPC serialisation
      queueMicrotask(() => other.msg.forEach((f) => f(copy)));
    },
    onMessage(fn) {
      self.msg.push(fn);
    },
    onClose(fn) {
      self.close.push(fn);
    },
    close() {
      if (self.closed) return;
      self.closed = other.closed = true;
      self.close.forEach((f) => f());
      other.close.forEach((f) => f());
    },
  });
  return [end(a, b), end(b, a)];
}
