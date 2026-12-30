import { HttpStatus, INestApplication, ValidationError, ValidationPipe } from '@nestjs/common';
import { NestFactory } from '@nestjs/core';
import { NestExpressApplication } from '@nestjs/platform-express';
import { DocumentBuilder, OpenAPIObject, SwaggerModule } from '@nestjs/swagger';
import helmet from 'helmet';
import { Logger } from 'nestjs-pino';
import { AppModule, AppOverrides } from './app.module';
import { AppConfig, loadConfig } from './config/config';
import { AppError } from './common/errors';
import { KYSELY, Database } from './db/database';

function flatten(errors: ValidationError[], parent = ''): { field: string; problems: string[] }[] {
  return errors.flatMap((e) => {
    const field = parent ? `${parent}.${e.property}` : e.property;
    const own = e.constraints ? [{ field, problems: Object.values(e.constraints) }] : [];
    return [...own, ...flatten(e.children ?? [], field)];
  });
}

/** Applies security headers, CORS, validation and logging to an app (prod and tests alike). */
export function configureApp(app: NestExpressApplication, config: AppConfig): void {
  app.useLogger(app.get(Logger));
  app.use(helmet());
  app.set('trust proxy', config.trustProxy);
  app.disable('x-powered-by');
  app.useBodyParser('json', { limit: '64kb' });
  app.enableCors({
    origin: config.corsOrigins.length ? config.corsOrigins : false,
    methods: ['GET', 'POST', 'PATCH', 'DELETE'],
    allowedHeaders: ['authorization', 'content-type'],
    maxAge: 600,
  });
  app.useGlobalPipes(
    new ValidationPipe({
      whitelist: true,
      forbidNonWhitelisted: true,
      transform: true,
      exceptionFactory: (errors) => {
        const details = flatten(errors);
        return new AppError(HttpStatus.BAD_REQUEST, 'validation_failed', details.flatMap((d) => d.problems).join('; '), {
          fields: details,
        });
      },
    }),
  );
  app.enableShutdownHooks();
}

export async function createApp(overrides: AppOverrides = {}): Promise<NestExpressApplication> {
  const config = overrides.config ?? loadConfig();
  const app = await NestFactory.create<NestExpressApplication>(AppModule.register({ ...overrides, config }), {
    bufferLogs: true,
    bodyParser: false,
  });
  configureApp(app, config);
  return app;
}

export function buildOpenApi(app: INestApplication): OpenAPIObject {
  const doc = new DocumentBuilder()
    .setTitle('Ledgerline sharing server')
    .setDescription(
      'Splitwise-style sharing for Ledgerline. Holds only what users choose to share: profiles, groups, shared ' +
        'expenses and settlements. Never the personal ledger, evidence, UTRs or account numbers. Money is integer ' +
        'paise. Balances are computed on read. The server never moves money: settle-up returns a upi://pay link.',
    )
    .setVersion('0.1.0')
    .addBearerAuth()
    .build();
  return SwaggerModule.createDocument(app, doc, { operationIdFactory: (controller, method) => `${controller.replace(/Controller$/, '')}_${method}` });
}

export async function closeApp(app: INestApplication): Promise<void> {
  const db = app.get<Database>(KYSELY);
  await app.close();
  await db.destroy();
}
