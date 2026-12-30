/**
 * Runtime configuration, read once from the environment.
 * Nothing secret has a default: JWT_SECRET must be set outside tests.
 */
export interface AppConfig {
  nodeEnv: string;
  port: number;
  databaseUrl: string | undefined;
  jwtSecret: string;
  jwtIssuer: string;
  accessTokenTtlSeconds: number;
  refreshTokenTtlDays: number;
  googleClientIds: string[];
  corsOrigins: string[];
  rateLimitPerMinute: number;
  authRateLimitPerMinute: number;
  inviteTtlHours: number;
  inviteBaseUrl: string;
  fcmServiceAccountPath: string | undefined;
  logLevel: string;
  trustProxy: boolean;
}

export const APP_CONFIG = Symbol('APP_CONFIG');

function int(env: NodeJS.ProcessEnv, key: string, fallback: number): number {
  const raw = env[key];
  if (raw === undefined || raw === '') return fallback;
  const n = Number(raw);
  if (!Number.isInteger(n) || n <= 0) throw new Error(`${key} must be a positive integer`);
  return n;
}

function list(raw: string | undefined): string[] {
  return (raw ?? '')
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): AppConfig {
  const jwtSecret = env.JWT_SECRET ?? '';
  if (jwtSecret.length < 32) {
    throw new Error('JWT_SECRET must be set and at least 32 characters long');
  }
  return {
    nodeEnv: env.NODE_ENV ?? 'development',
    port: int(env, 'PORT', 3000),
    databaseUrl: env.DATABASE_URL,
    jwtSecret,
    jwtIssuer: env.JWT_ISSUER ?? 'ledgerline-sharing',
    accessTokenTtlSeconds: int(env, 'ACCESS_TOKEN_TTL_SECONDS', 900),
    refreshTokenTtlDays: int(env, 'REFRESH_TOKEN_TTL_DAYS', 30),
    googleClientIds: list(env.GOOGLE_CLIENT_IDS),
    corsOrigins: list(env.CORS_ORIGINS),
    rateLimitPerMinute: int(env, 'RATE_LIMIT_PER_MIN', 120),
    authRateLimitPerMinute: int(env, 'AUTH_RATE_LIMIT_PER_MIN', 20),
    inviteTtlHours: int(env, 'INVITE_TTL_HOURS', 168),
    inviteBaseUrl: env.INVITE_BASE_URL ?? 'ledgerline://invite/',
    fcmServiceAccountPath: env.FCM_SERVICE_ACCOUNT_PATH || undefined,
    logLevel: env.LOG_LEVEL ?? 'info',
    trustProxy: env.TRUST_PROXY === 'true',
  };
}
