/* Writes server/openapi.json from the controllers and DTOs. Needs no database. */
import { writeFileSync } from 'fs';
import { join } from 'path';
import { buildOpenApi, closeApp, createApp } from '../src/bootstrap';
import { loadConfig } from '../src/config/config';
import { createPgDatabase } from '../src/db/database';

export const OPENAPI_PATH = join(__dirname, '..', 'openapi.json');

export async function generateOpenApi(): Promise<string> {
  const config = { ...loadConfig({ JWT_SECRET: 'openapi-generation-only-not-a-real-secret', LOG_LEVEL: 'silent' }) };
  // A pg pool connects lazily, so nothing is opened here.
  const app = await createApp({ config, db: createPgDatabase('postgres://unused@127.0.0.1:1/none') });
  try {
    return JSON.stringify(buildOpenApi(app), null, 2) + '\n';
  } finally {
    await closeApp(app);
  }
}

if (require.main === module) {
  generateOpenApi()
    .then((json) => {
      writeFileSync(OPENAPI_PATH, json);
      // eslint-disable-next-line no-console
      console.log(`wrote ${OPENAPI_PATH}`);
    })
    .catch((err) => {
      // eslint-disable-next-line no-console
      console.error(err);
      process.exit(1);
    });
}
