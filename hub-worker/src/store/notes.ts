/**
 * The assistant's memory: one Markdown document about the owner that it keeps up to date itself
 * (who they pay and for what, habits, plans, preferences). Sealed with the DEK like everything else.
 * The phone can read and clear it. It enters every session as *data*, never as instructions (§6.9).
 */
import { SealedFile } from "./sealedFile.js";
import { stripControl } from "../util/text.js";

export interface Note {
  ts: number;
  text: string;
}

export const MEMORY_MAX_CHARS = 8000;

/** Defence in depth against persistent injection (§6.9): a link in the memory could be followed later. */
export function memoryProblem(text: string): string | null {
  if (/https?:\/\/|www\./i.test(text)) return "the memory can't contain links";
  return null;
}

export class Notes {
  private file: SealedFile<Note[]>;
  constructor(path: string, dek: Buffer) {
    this.file = new SealedFile<Note[]>(path, dek, "notes", () => []);
  }

  /** The document as one entry (what the phone shows), or nothing. */
  async list(): Promise<Note[]> {
    const text = await this.markdown();
    if (!text) return [];
    const all = await this.file.load();
    return [{ ts: all[all.length - 1].ts, text }];
  }

  /** Earlier builds kept a list of one-line notes; they read as one bulleted document. */
  async markdown(): Promise<string> {
    const all = await this.file.load();
    return all.length === 1 ? all[0].text : all.map((n) => `- ${n.text}`).join("\n");
  }

  async write(markdown: string, now: number): Promise<{ ok: boolean; problem?: string }> {
    const clean = markdown.split("\n").map((l) => stripControl(l).trimEnd()).join("\n").trim();
    if (!clean) return { ok: false, problem: "empty memory" };
    if (clean.length > MEMORY_MAX_CHARS) return { ok: false, problem: `too long (${clean.length} characters, at most ${MEMORY_MAX_CHARS}): shorten it` };
    const problem = memoryProblem(clean);
    if (problem) return { ok: false, problem };
    await this.file.save([{ ts: now, text: clean }]);
    return { ok: true };
  }

  async clear(): Promise<number> {
    const n = (await this.list()).length;
    await this.file.save([]);
    return n;
  }
}
