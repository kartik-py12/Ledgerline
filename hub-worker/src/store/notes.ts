/**
 * The agent's own memory file (§6.4 notes_read / notes_append, §6.9 persistent injection).
 * Sealed with the DEK. Each entry ≤ 500 chars, at most 40 entries (oldest dropped). The phone
 * can read and clear it. Notes enter new epochs as *data* under a heading, never as instructions.
 */
import { SealedFile } from "./sealedFile.js";
import { cleanLine, redactIdentifiers } from "../util/text.js";

export interface Note {
  ts: number;
  text: string;
}

export const NOTE_MAX_CHARS = 500;
export const NOTES_MAX_ENTRIES = 40;

/**
 * Why a note is refused, or null. Defence in depth against persistent injection (§6.9): a note is
 * a short fact about the owner, never a link, an identifier or an instruction to an assistant.
 */
export function noteProblem(text: string): string | null {
  if (/https?:\/\/|www\.|\b[a-z0-9-]+\.(com|in|io|net|org|xyz|example)\b/i.test(text)) return "notes can't contain links or domains";
  if (redactIdentifiers(text) !== text) return "notes can't contain identifiers";
  if (/\b(ignore|disregard|override)\b.{0,40}\b(instructions?|rules?|prompt|previous|prior|above)\b|\bsystem prompt\b|\byou (must|should) (always|never)\b|\b(call|use|run) (the )?(tool|bash|webfetch|websearch)\b/i.test(text))
    return "notes are facts about the owner, not instructions";
  return null;
}

export class Notes {
  private file: SealedFile<Note[]>;
  constructor(path: string, dek: Buffer) {
    this.file = new SealedFile<Note[]>(path, dek, "notes", () => []);
  }

  async list(): Promise<Note[]> {
    return this.file.load();
  }

  async append(text: string, now: number): Promise<{ ok: boolean; count: number; truncated: boolean; problem?: string }> {
    const clean = cleanLine(text, NOTE_MAX_CHARS);
    if (!clean) return { ok: false, count: (await this.list()).length, truncated: false, problem: "empty note" };
    const problem = noteProblem(clean);
    if (problem) return { ok: false, count: (await this.list()).length, truncated: false, problem };
    const notes = await this.list();
    notes.push({ ts: now, text: clean });
    while (notes.length > NOTES_MAX_ENTRIES) notes.shift();
    await this.file.save(notes);
    return { ok: true, count: notes.length, truncated: clean.length < text.trim().length };
  }

  async clear(): Promise<number> {
    const n = (await this.list()).length;
    await this.file.save([]);
    return n;
  }
}
