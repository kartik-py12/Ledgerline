import { unauthorized } from '../../src/common/errors';
import type { GoogleIdentity, GoogleTokenVerifier } from '../../src/auth/google-verifier';
import type { FcmSender, PushMessage, SendOutcome } from '../../src/notifications/fcm-sender';

/**
 * Fake Google verifier: a token is "fake." + base64url(JSON identity).
 * Anything else is rejected, like a bad signature would be.
 */
export class FakeGoogleVerifier implements GoogleTokenVerifier {
  calls = 0;

  static token(identity: Partial<GoogleIdentity> & { sub: string }): string {
    const full: GoogleIdentity = {
      email: `${identity.sub}@example.test`,
      emailVerified: true,
      name: identity.sub,
      picture: null,
      ...identity,
    };
    return 'fake.' + Buffer.from(JSON.stringify(full)).toString('base64url');
  }

  async verify(idToken: string): Promise<GoogleIdentity> {
    this.calls++;
    if (!idToken.startsWith('fake.')) throw unauthorized('invalid Google ID token');
    try {
      return JSON.parse(Buffer.from(idToken.slice(5), 'base64url').toString('utf8')) as GoogleIdentity;
    } catch {
      throw unauthorized('invalid Google ID token');
    }
  }
}

/** Records pushes. Tokens starting with "dead" are reported invalid, like FCM UNREGISTERED. */
export class FakeFcmSender implements FcmSender {
  sent: { token: string; message: PushMessage }[] = [];

  async send(token: string, message: PushMessage): Promise<SendOutcome> {
    if (token.startsWith('dead')) return 'invalid_token';
    this.sent.push({ token, message });
    return 'sent';
  }
}
