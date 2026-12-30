/**
 * Insight cards (hub-architecture.md §8): stored sealed on the Mac until the phone acks them,
 * pushed on the next phone connection, idempotent by id. Proposals ride on cards and are applied
 * only on the phone after a tap (insights.ack action "accept").
 */
import { SealedFile } from "../store/sealedFile.js";
import { newId } from "../util/ids.js";
import { cleanLine } from "../util/text.js";
import type { Outcome } from "../agent/supervisor.js";
import type { Proposal } from "../agent/turn.js";

export type InsightKind = "digest" | "trend" | "alert" | "goal" | "wish" | "tip" | "answer";

export interface InsightCard {
  id: string;
  kind: InsightKind;
  title: string;
  body: string;
  speech: string | null;
  numbers: Array<{ label: string; paise: number; source: string }>;
  proposalId: string | null;
  proposal: Proposal | null;
  createdAt: number;
  asOf: number;
  basedOnSeq: number;
  refs: { categories: string[]; txnIds: string[] };
  ttlHours: number;
  confidence: "high" | "medium" | "low";
  provenance: "ai";
  sources: Array<{ title: string; url: string }>;
}

interface Stored {
  card: InsightCard;
  ack: "seen" | "dismiss" | "accept" | null;
  deliveredTo: string[];
}

const MAX_CARDS = 200;
const KEEP_MS = 14 * 24 * 3600_000;

export function cardFromOutcome(kind: InsightKind, o: Outcome, now: number, basedOnSeq: number, refs: Partial<InsightCard["refs"]> = {}, ttlHours = 24): InsightCard {
  const body = cleanLine(o.card.display.lines.join(" · "), 140);
  return {
    id: newId("ins"),
    kind,
    title: o.card.display.title,
    body,
    speech: o.card.speech || null,
    numbers: o.card.display.numbers,
    proposalId: o.proposals[0]?.id ?? null,
    proposal: o.proposals[0] ?? null,
    createdAt: now,
    asOf: now,
    basedOnSeq,
    refs: { categories: refs.categories ?? [], txnIds: refs.txnIds ?? [] },
    ttlHours,
    confidence: o.card.unverified ? "low" : o.card.display.numbers.length ? "high" : "medium",
    provenance: "ai",
    sources: o.card.sources,
  };
}

export function isNothingNew(o: Outcome): boolean {
  return /^nothing new\b/i.test(o.card.display.title.trim());
}

export class InsightStore {
  private file: SealedFile<Stored[]>;
  private cache: Stored[] | null = null;
  private chain: Promise<unknown> = Promise.resolve();

  constructor(path: string, dek: Buffer) {
    this.file = new SealedFile<Stored[]>(path, dek, "insights", () => []);
  }

  private async all(): Promise<Stored[]> {
    if (!this.cache) this.cache = await this.file.load();
    return this.cache;
  }

  private save(): Promise<void> {
    const snap = structuredClone(this.cache ?? []);
    const p = this.chain.then(() => this.file.save(snap));
    this.chain = p.catch(() => {});
    return p;
  }

  async add(card: InsightCard, now: number): Promise<void> {
    const xs = await this.all();
    if (xs.some((s) => s.card.id === card.id)) return;
    xs.push({ card, ack: null, deliveredTo: [] });
    this.prune(xs, now);
    await this.save();
  }

  private prune(xs: Stored[], now: number): void {
    const keep = xs.filter((s) => now - s.card.createdAt < KEEP_MS && !(s.ack === "dismiss" && now - s.card.createdAt > 24 * 3600_000));
    keep.sort((a, b) => a.card.createdAt - b.card.createdAt);
    this.cache = keep.slice(-MAX_CARDS);
  }

  /** Cards for the phone, newest first: not dismissed, not past TTL. */
  async list(limit: number, now: number): Promise<Array<InsightCard & { ack: Stored["ack"]; stale: boolean }>> {
    const xs = await this.all();
    return xs
      .filter((s) => s.ack !== "dismiss")
      .map((s) => ({ ...s.card, ack: s.ack, stale: now - s.card.createdAt > s.card.ttlHours * 3600_000 }))
      .sort((a, b) => b.createdAt - a.createdAt)
      .slice(0, limit);
  }

  /** Not yet acked and not yet pushed to this device. */
  async pendingFor(deviceId: string): Promise<InsightCard[]> {
    return (await this.all()).filter((s) => s.ack === null && !s.deliveredTo.includes(deviceId)).map((s) => s.card);
  }

  async markDelivered(ids: string[], deviceId: string): Promise<void> {
    let changed = false;
    for (const s of await this.all()) {
      if (ids.includes(s.card.id) && !s.deliveredTo.includes(deviceId)) {
        s.deliveredTo.push(deviceId);
        changed = true;
      }
    }
    if (changed) await this.save();
  }

  /** Idempotent ack. Returns the proposals the owner accepted (for the log). */
  async ack(ids: string[], action: "seen" | "dismiss" | "accept"): Promise<{ updated: number; accepted: Proposal[] }> {
    let updated = 0;
    const accepted: Proposal[] = [];
    for (const s of await this.all()) {
      if (!ids.includes(s.card.id)) continue;
      if (s.ack === action) continue;
      // accept/dismiss are final; seen never downgrades them.
      if (action === "seen" && s.ack !== null) continue;
      s.ack = action;
      updated++;
      if (action === "accept" && s.card.proposal) accepted.push(s.card.proposal);
    }
    if (updated) await this.save();
    return { updated, accepted };
  }

  async countKindSince(kind: InsightKind, since: number): Promise<number> {
    return (await this.all()).filter((s) => s.card.kind === kind && s.card.createdAt >= since).length;
  }

  async flush(): Promise<void> {
    await this.chain;
  }
}
