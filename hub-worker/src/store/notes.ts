/**
 * The agent's own memory file (§6.4 notes_read / notes_append, §6.9 persistent injection).
 * Sealed with the DEK. Each entry ≤ 500 chars, at most 40 entries (oldest dropped). The phone
 * can read and clear it. Notes enter new epochs as *data* under a heading, never as instructions.
 */
import { SealedFile } from "./sealedFile.js";
import { cleanLine } from "../util/text.js";

export interface Note {
  ts: number;
  text: string;
}

export const NOTE_MAX_CHARS = 500;
export const NOTES_MAX_ENTRIES = 40;

export class Notes {
  private file: SealedFile<Note[]>;
  constructor(path: string, dek: Buffer) {
    this.file = new SealedFile<Note[]>(path, dek, "notes", () => []);
  }

  async list(): Promise<Note[]> {
    return this.file.load();
  }

  async append(text: string, now: number): Promise<{ ok: boolean; count: number; truncated: boolean }> {
    const clean = cleanLine(text, NOTE_MAX_CHARS);
    if (!clean) return { ok: false, count: (await this.list()).length, truncated: false };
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
