import { mkdir, readdir, rename, rm, stat, writeFile, open } from "node:fs/promises";
import { join } from "node:path";

export async function ensureDir(dir: string): Promise<void> {
  await mkdir(dir, { recursive: true, mode: 0o700 });
}

/** Atomic replace: write a temp file then rename. */
export async function writeAtomic(file: string, data: string): Promise<void> {
  const tmp = `${file}.${process.pid}.${Date.now()}.tmp`;
  await writeFile(tmp, data, { mode: 0o600 });
  await rename(tmp, file);
}

/** Append one line with O_APPEND and fsync-free (the log is best-effort durable per line). */
export async function appendLine(file: string, line: string): Promise<void> {
  const fh = await open(file, "a", 0o600);
  try {
    await fh.write(line.endsWith("\n") ? line : line + "\n");
  } finally {
    await fh.close();
  }
}

/** Recursively counts files and bytes under dir, then deletes it. Missing dir → zeros. */
export async function wipeDir(dir: string): Promise<{ files: number; bytes: number }> {
  let files = 0;
  let bytes = 0;
  const walk = async (d: string): Promise<void> => {
    let entries: import("node:fs").Dirent[];
    try {
      entries = await readdir(d, { withFileTypes: true });
    } catch {
      return;
    }
    for (const e of entries) {
      const p = join(d, e.name);
      if (e.isDirectory()) await walk(p);
      else {
        try {
          const s = await stat(p);
          files++;
          bytes += s.size;
        } catch {}
      }
    }
  };
  await walk(dir);
  await rm(dir, { recursive: true, force: true });
  return { files, bytes };
}
