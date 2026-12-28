import { Controller, Get, Inject, ServiceUnavailableException } from '@nestjs/common';
import { ApiOkResponse, ApiProperty, ApiTags } from '@nestjs/swagger';
import { SkipThrottle } from '@nestjs/throttler';
import { sql } from 'kysely';
import { Public } from '../common/auth.decorators';
import { Database, KYSELY } from '../db/database';

export class HealthView {
  @ApiProperty({ example: 'ok' }) status: string;
  @ApiProperty({ example: 'ok' }) db: string;
  @ApiProperty() version: string;
}

@ApiTags('health')
@Public()
@SkipThrottle()
@Controller('health')
export class HealthController {
  constructor(@Inject(KYSELY) private readonly db: Database) {}

  @Get()
  @ApiOkResponse({ type: HealthView })
  async health(): Promise<HealthView> {
    try {
      await sql`select 1`.execute(this.db);
    } catch {
      throw new ServiceUnavailableException({ status: 'degraded', db: 'down' });
    }
    return { status: 'ok', db: 'ok', version: process.env.npm_package_version ?? '0.1.0' };
  }
}
