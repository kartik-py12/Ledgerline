import { isIP } from 'net';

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
  /**
   * Express 'trust proxy': false (direct), true (any proxy; only when the port
   * can't be reached except through it), a hop count, or the proxy addresses
   * (CIDRs or loopback/linklocal/uniquelocal).
   */
  trustProxy: boolean | number | string[];
}

export const APP_CONFIG = Symbol('APP_CONFIG');

const PROXY_NAMES = new Set(['loopback', 'linklocal', 'uniquelocal']);

function proxyEntryValid(entry: string): boolean {
  if (PROXY_NAMES.has(entry)) return true;
  const [addr, bits, ...rest] = entry.split('/');
  const family = isIP(addr);
  if (family === 0 || rest.length > 0) return false;
  if (bits === undefined) return true;
  const n = Number(bits);
  return /^\d+$/.test(bits) && n <= (family === 4 ? 32 : 128);
}

/**
 * TRUST_PROXY. Must be set in production: behind the compose reverse proxy,
 * leaving it false puts every client in one rate-limit bucket (review A5).
 */
function trustProxy(env: NodeJS.ProcessEnv): boolean | number | string[] {
  const raw = env.TRUST_PROXY?.trim();
  if (raw === undefined || raw === '') {
    if (env.NODE_ENV === 'production') {
      throw new Error(
        'TRUST_PROXY must be set in production: the proxy addresses (e.g. "loopback, 172.16.0.0/12"), ' +
          'a hop count, true, or false if clients connect directly',
      );
    }
    return false;
  }
  if (raw === 'false') return false;
  if (raw === 'true') return true;
  if (/^\d+$/.test(raw)) return Number(raw);
  const entries = list(raw);
  if (entries.length === 0 || !entries.every(proxyEntryValid)) {
    throw new Error('TRUST_PROXY must be true, false, a hop count, or a comma-separated list of proxy addresses/CIDRs');
  }
  return entries;
}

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
    trustProxy: trustProxy(env),
  };
}
