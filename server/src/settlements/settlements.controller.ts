import { Body, Controller, Delete, Get, HttpCode, Param, ParseUUIDPipe, Patch, Post, Query } from '@nestjs/common';
import { ApiBearerAuth, ApiCreatedResponse, ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { ActivityService } from '../activity/activity.service';
import { AuditEntryView } from '../activity/activity.dto';
import { DeleteQuery } from '../expenses/expenses.dto';
import {
  CreateSettlementDto,
  ListSettlementsQuery,
  SettlementView,
  SettleUpLinkView,
  SettleUpQuery,
  UpdateSettlementDto,
} from './settlements.dto';
import { SettlementsService } from './settlements.service';

@ApiTags('settlements')
@ApiBearerAuth()
@Controller('groups/:groupId')
export class SettlementsController {
  constructor(
    private readonly settlements: SettlementsService,
    private readonly activity: ActivityService,
  ) {}

  @Get('settle-up')
  @ApiOkResponse({
    type: SettleUpLinkView,
    description: 'upi://pay link for your own UPI app. The server never moves money.',
  })
  settleUp(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Query() q: SettleUpQuery,
  ): Promise<SettleUpLinkView> {
    return this.settlements.settleUpLink(u.userId, groupId, q);
  }

  @Post('settlements')
  @ApiCreatedResponse({ type: SettlementView, description: 'Records a payment made outside the app. Idempotent on id.' })
  create(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Body() dto: CreateSettlementDto,
  ): Promise<SettlementView> {
    return this.settlements.create(u.userId, groupId, dto);
  }

  @Get('settlements')
  @ApiOkResponse({ type: [SettlementView] })
  list(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Query() q: ListSettlementsQuery,
  ): Promise<SettlementView[]> {
    return this.settlements.list(u.userId, groupId, q);
  }

  @Get('settlements/:settlementId')
  @ApiOkResponse({ type: SettlementView })
  get(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('settlementId', ParseUUIDPipe) id: string,
  ): Promise<SettlementView> {
    return this.settlements.get(u.userId, groupId, id);
  }

  @Patch('settlements/:settlementId')
  @ApiOkResponse({ type: SettlementView, description: 'Needs the current version; 409 version_conflict otherwise.' })
  update(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('settlementId', ParseUUIDPipe) id: string,
    @Body() dto: UpdateSettlementDto,
  ): Promise<SettlementView> {
    return this.settlements.update(u.userId, groupId, id, dto);
  }

  @Delete('settlements/:settlementId')
  @HttpCode(204)
  @ApiNoContentResponse({ description: 'Soft delete, idempotent.' })
  remove(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('settlementId', ParseUUIDPipe) id: string,
    @Query() q: DeleteQuery,
  ): Promise<void> {
    return this.settlements.remove(u.userId, groupId, id, q.version);
  }

  @Get('settlements/:settlementId/history')
  @ApiOkResponse({ type: [AuditEntryView] })
  async history(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('settlementId', ParseUUIDPipe) id: string,
  ): Promise<AuditEntryView[]> {
    await this.settlements.get(u.userId, groupId, id, true);
    return this.activity.history('settlement', id);
  }
}
