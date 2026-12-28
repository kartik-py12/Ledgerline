import { ExecutionContext, SetMetadata } from '@nestjs/common';

export const AUTH_RATE_LIMITED = 'ledgerline:authRateLimited';
/** Puts a route under the stricter AUTH_RATE_LIMIT_PER_MIN bucket (per IP). */
export const AuthRateLimited = () => SetMetadata(AUTH_RATE_LIMITED, true);

export function isAuthRateLimited(ctx: ExecutionContext): boolean {
  return (
    Reflect.getMetadata(AUTH_RATE_LIMITED, ctx.getHandler()) === true ||
    Reflect.getMetadata(AUTH_RATE_LIMITED, ctx.getClass()) === true
  );
}
