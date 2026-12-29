/**
 * AES-256-GCM sealing with the replica DEK. Every sealed item carries a purpose string as AAD,
 * so a log line can't be replayed as a notes entry or a session-store entry. An optional context
 * binds an item to where it is stored (replica rows: "entity:id"), so sealed rows can't be swapped
 * between rows either (review B7).
 * Wire form (one line, ASCII): "v1." + base64url(iv(12) || ciphertext || tag(16)).
 */
import { createCipheriv, createDecipheriv, randomBytes } from "node:crypto";

export type Purpose = "log" | "notes" | "session" | "replica" | "state" | "insights" | "outbox";

const PREFIX = "v1.";

export class SealError extends Error {}

function aad(purpose: Purpose, context?: string): Buffer {
  return Buffer.from(context === undefined ? `ledgerline:${purpose}` : `ledgerline:${purpose}:${context}`);
}

export function seal(key: Buffer, purpose: Purpose, plaintext: string | Buffer, context?: string): string {
  if (key.length !== 32) throw new SealError("DEK must be 32 bytes");
  const iv = randomBytes(12);
  const c = createCipheriv("aes-256-gcm", key, iv);
  c.setAAD(aad(purpose, context));
  const ct = Buffer.concat([c.update(typeof plaintext === "string" ? Buffer.from(plaintext, "utf8") : plaintext), c.final()]);
  return PREFIX + Buffer.concat([iv, ct, c.getAuthTag()]).toString("base64url");
}

export function openSealed(key: Buffer, purpose: Purpose, sealed: string, context?: string): Buffer {
  if (!sealed.startsWith(PREFIX)) throw new SealError("unknown sealed format");
  const raw = Buffer.from(sealed.slice(PREFIX.length), "base64url");
  if (raw.length < 12 + 16) throw new SealError("sealed item too short");
  const iv = raw.subarray(0, 12);
  const tag = raw.subarray(raw.length - 16);
  const ct = raw.subarray(12, raw.length - 16);
  const d = createDecipheriv("aes-256-gcm", key, iv);
  d.setAAD(aad(purpose, context));
  d.setAuthTag(tag);
  try {
    return Buffer.concat([d.update(ct), d.final()]);
  } catch {
    throw new SealError("sealed item failed authentication");
  }
}

export function sealJson(key: Buffer, purpose: Purpose, value: unknown, context?: string): string {
  return seal(key, purpose, JSON.stringify(value), context);
}

export function openJson<T = unknown>(key: Buffer, purpose: Purpose, sealed: string, context?: string): T {
  return JSON.parse(openSealed(key, purpose, sealed, context).toString("utf8")) as T;
}
