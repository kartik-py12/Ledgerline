import { OAuth2Client } from 'google-auth-library';
import { unauthorized } from '../common/errors';

export interface GoogleIdentity {
  sub: string;
  email: string | null;
  emailVerified: boolean;
  name: string | null;
  picture: string | null;
}

/** Verifies a Google ID token. Swapped for a fake in tests. */
export interface GoogleTokenVerifier {
  verify(idToken: string): Promise<GoogleIdentity>;
}

export const GOOGLE_VERIFIER = Symbol('GOOGLE_VERIFIER');

/** Real verifier: checks signature, expiry, issuer and audience against GOOGLE_CLIENT_IDS. */
export class GoogleAuthLibraryVerifier implements GoogleTokenVerifier {
  private readonly client = new OAuth2Client();

  constructor(private readonly clientIds: string[]) {}

  async verify(idToken: string): Promise<GoogleIdentity> {
    if (this.clientIds.length === 0) throw unauthorized('Google sign-in is not configured (GOOGLE_CLIENT_IDS)');
    let payload;
    try {
      const ticket = await this.client.verifyIdToken({ idToken, audience: this.clientIds });
      payload = ticket.getPayload();
    } catch {
      throw unauthorized('invalid Google ID token');
    }
    if (!payload?.sub) throw unauthorized('invalid Google ID token');
    return {
      sub: payload.sub,
      email: payload.email ?? null,
      emailVerified: payload.email_verified === true,
      name: payload.name ?? null,
      picture: payload.picture ?? null,
    };
  }
}
