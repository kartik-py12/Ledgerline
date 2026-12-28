import { readFileSync } from 'fs';
import { GoogleAuth } from 'google-auth-library';

export interface PushMessage {
  title: string;
  body: string;
  /** String-only data payload (FCM requirement). Never carries personal-ledger data. */
  data: Record<string, string>;
}

export type SendOutcome = 'sent' | 'invalid_token' | 'failed';

/** Sends one push to one device token. Fake in tests; real one uses FCM HTTP v1. */
export interface FcmSender {
  send(token: string, message: PushMessage): Promise<SendOutcome>;
}

export const FCM_SENDER = Symbol('FCM_SENDER');

/** Used when FCM_SERVICE_ACCOUNT_PATH is not set: drops messages. */
export class NoopFcmSender implements FcmSender {
  async send(): Promise<SendOutcome> {
    return 'failed';
  }
}

/**
 * Real FCM HTTP v1 sender. Reads a service-account JSON from the path in
 * FCM_SERVICE_ACCOUNT_PATH (never committed). Not exercised in tests.
 */
export class HttpV1FcmSender implements FcmSender {
  private readonly auth: GoogleAuth;
  private readonly projectId: string;

  constructor(serviceAccountPath: string) {
    const creds = JSON.parse(readFileSync(serviceAccountPath, 'utf8')) as { project_id?: string };
    if (!creds.project_id) throw new Error('service account JSON has no project_id');
    this.projectId = creds.project_id;
    this.auth = new GoogleAuth({
      keyFile: serviceAccountPath,
      scopes: ['https://www.googleapis.com/auth/firebase.messaging'],
    });
  }

  async send(token: string, message: PushMessage): Promise<SendOutcome> {
    const client = await this.auth.getClient();
    const access = await client.getAccessToken();
    const res = await fetch(`https://fcm.googleapis.com/v1/projects/${this.projectId}/messages:send`, {
      method: 'POST',
      headers: { authorization: `Bearer ${access.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        message: { token, notification: { title: message.title, body: message.body }, data: message.data },
      }),
      signal: AbortSignal.timeout(10_000),
    });
    if (res.ok) return 'sent';
    if (res.status === 404 || res.status === 400) {
      const text = await res.text();
      if (/UNREGISTERED|INVALID_ARGUMENT/.test(text)) return 'invalid_token';
    }
    return 'failed';
  }
}
