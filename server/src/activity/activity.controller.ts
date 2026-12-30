import { Controller, Get, Query } from '@nestjs/common';
import { ApiBearerAuth, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { Database, KYSELY } from '../db/database';
import { Inject } from '@nestjs/common';
import { requireMember } from '../groups/group-access';
import { ActivityItemView, ActivityQuery } from './activity.dto';
import { ActivityService } from './activity.service';

@ApiTags('activity')
@ApiBearerAuth()
@Controller('activity')
export class ActivityController {
  constructor(
    private readonly activity: ActivityService,
    @Inject(KYSELY) private readonly db: Database,
  ) {}

  @Get()
  @ApiOkResponse({ type: [ActivityItemView], description: 'Newest first. Page with ?before=<last id>.' })
  async feed(@CurrentUser() u: AuthUser, @Query() q: ActivityQuery): Promise<ActivityItemView[]> {
    if (q.groupId) await requireMember(this.db, q.groupId, u.userId);
    return this.activity.feed(u.userId, { groupId: q.groupId, before: q.before, limit: q.limit ?? 50 });
  }
}
