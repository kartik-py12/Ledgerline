import { readFileSync } from 'fs';
import { generateOpenApi, OPENAPI_PATH } from '../../scripts/openapi';

describe('openapi.json', () => {
  it('is up to date (run npm run openapi after changing routes or DTOs)', async () => {
    const generated = await generateOpenApi();
    expect(JSON.parse(readFileSync(OPENAPI_PATH, 'utf8'))).toEqual(JSON.parse(generated));
    const doc = JSON.parse(generated);
    expect(Object.keys(doc.paths)).toEqual(
      expect.arrayContaining(['/auth/google', '/groups/{groupId}/expenses', '/groups/{groupId}/settle-up', '/invites/{token}/accept']),
    );
  });
});
