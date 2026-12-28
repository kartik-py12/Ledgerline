/** A small JSON document sealed with the DEK, replaced atomically on every save. */
import { readFile } from "node:fs/promises";
import { dirname } from "node:path";
import { openJson, sealJson, type Purpose } from "../crypto/seal.js";
import { ensureDir, writeAtomic } from "./fsutil.js";

export class SealedFile<T> {
  constructor(private file: string, private dek: Buffer, private purpose: Purpose, private initial: () => T) {}

  async load(): Promise<T> {
    try {
      const raw = (await readFile(this.file, "utf8")).trim();
      if (!raw) return this.initial();
      return openJson<T>(this.dek, this.purpose, raw);
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code === "ENOENT") return this.initial();
      throw e;
    }
  }

  async save(v: T): Promise<void> {
    await ensureDir(dirname(this.file));
    await writeAtomic(this.file, sealJson(this.dek, this.purpose, v));
  }
}
