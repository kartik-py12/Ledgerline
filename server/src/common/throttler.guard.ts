import { Injectable } from '@nestjs/common';
import { ThrottlerGuard } from '@nestjs/throttler';

/** Rate limits per signed-in user when known (guard runs after auth), else per client IP. */
@Injectable()
export class UserThrottlerGuard extends ThrottlerGuard {
  protected override async getTracker(req: Record<string, any>): Promise<string> {
    const userId = (req.user as { userId?: string } | undefined)?.userId;
    return userId ? `user:${userId}` : `ip:${req.ip ?? 'unknown'}`;
  }
}
