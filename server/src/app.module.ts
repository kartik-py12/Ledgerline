import { DynamicModule, Module } from '@nestjs/common';
import { APP_GUARD } from '@nestjs/core';
import { JwtModule } from '@nestjs/jwt';
import { ThrottlerModule } from '@nestjs/throttler';
import { LoggerModule } from 'nestjs-pino';
import type { IncomingMessage } from 'http';
import { APP_CONFIG, AppConfig, loadConfig } from './config/config';
import { createPgDatabase, Database, KYSELY } from './db/database';
import { isAuthRateLimited } from './common/rate-limit';
import { UserThrottlerGuard } from './common/throttler.guard';
import { AccessTokenGuard } from './auth/access-token.guard';
import { AuthController } from './auth/auth.controller';
import { AuthService } from './auth/auth.service';
import { GOOGLE_VERIFIER, GoogleAuthLibraryVerifier, GoogleTokenVerifier } from './auth/google-verifier';
import { TokensService } from './auth/tokens.service';
import { UsersController } from './users/users.controller';
import { UsersService } from './users/users.service';
import { FriendsController } from './friends/friends.controller';
import { FriendsService } from './friends/friends.service';
import { GroupsController } from './groups/groups.controller';
import { GroupsService } from './groups/groups.service';
import { InvitesController } from './invites/invites.controller';
import { InvitesService } from './invites/invites.service';
import { ExpensesController } from './expenses/expenses.controller';
import { ExpensesService } from './expenses/expenses.service';
import { SettlementsController } from './settlements/settlements.controller';
import { SettlementsService } from './settlements/settlements.service';
import { ActivityController } from './activity/activity.controller';
import { ActivityService } from './activity/activity.service';
import { DevicesController } from './devices/devices.controller';
import { NotificationsService } from './notifications/notifications.service';
import { FCM_SENDER, FcmSender, HttpV1FcmSender, NoopFcmSender } from './notifications/fcm-sender';
import { HealthController } from './health/health.controller';

export interface AppOverrides {
  config?: AppConfig;
  db?: Database;
  googleVerifier?: GoogleTokenVerifier;
  fcmSender?: FcmSender;
}

/** Hides invite tokens and auth headers from request logs. */
export function redactUrl(url: string | undefined): string | undefined {
  return url?.replace(/\/invites\/(?!by-id\/)[A-Za-z0-9_-]{8,}/, '/invites/[token]');
}

@Module({})
export class AppModule {
  static register(overrides: AppOverrides = {}): DynamicModule {
    const config = overrides.config ?? loadConfig();
    return {
      module: AppModule,
      imports: [
        LoggerModule.forRoot({
          pinoHttp: {
            level: config.logLevel,
            redact: ['req.headers.authorization', 'req.headers.cookie'],
            serializers: {
              req: (req: IncomingMessage & { id?: unknown }) => ({ id: req.id, method: req.method, url: redactUrl(req.url) }),
              res: (res: { statusCode: number }) => ({ statusCode: res.statusCode }),
            },
            customProps: (req) => ({ userId: (req as IncomingMessage & { user?: { userId: string } }).user?.userId }),
            autoLogging: { ignore: (req) => req.url === '/health' },
          },
        }),
        ThrottlerModule.forRoot({
          throttlers: [
            { name: 'default', ttl: 60_000, limit: config.rateLimitPerMinute },
            {
              name: 'auth',
              ttl: 60_000,
              limit: config.authRateLimitPerMinute,
              skipIf: (ctx) => !isAuthRateLimited(ctx),
            },
          ],
        }),
        JwtModule.register({}),
      ],
      controllers: [
        HealthController,
        AuthController,
        UsersController,
        FriendsController,
        GroupsController,
        InvitesController,
        ExpensesController,
        SettlementsController,
        ActivityController,
        DevicesController,
      ],
      providers: [
        { provide: APP_CONFIG, useValue: config },
        {
          provide: KYSELY,
          useFactory: () => {
            if (overrides.db) return overrides.db;
            if (!config.databaseUrl) throw new Error('DATABASE_URL is required');
            return createPgDatabase(config.databaseUrl);
          },
        },
        {
          provide: GOOGLE_VERIFIER,
          useFactory: () => overrides.googleVerifier ?? new GoogleAuthLibraryVerifier(config.googleClientIds),
        },
        {
          provide: FCM_SENDER,
          useFactory: () =>
            overrides.fcmSender ??
            (config.fcmServiceAccountPath ? new HttpV1FcmSender(config.fcmServiceAccountPath) : new NoopFcmSender()),
        },
        TokensService,
        AuthService,
        UsersService,
        FriendsService,
        GroupsService,
        InvitesService,
        ExpensesService,
        SettlementsService,
        ActivityService,
        NotificationsService,
        // Order matters: authenticate first so the throttler can key on the user.
        { provide: APP_GUARD, useClass: AccessTokenGuard },
        { provide: APP_GUARD, useClass: UserThrottlerGuard },
      ],
    };
  }
}
