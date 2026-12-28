import { Body, Controller, Delete, Get, HttpCode, Param, ParseUUIDPipe, Patch, Post } from '@nestjs/common';
import { ApiBearerAuth, ApiCreatedResponse, ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import {
  AddMemberDto,
  BalancesView,
  CreateGroupDto,
  GroupSummaryView,
  GroupView,
  MemberView,
  UpdateGroupDto,
  UpdateMemberDto,
} from './groups.dto';
import { GroupsService } from './groups.service';

@ApiTags('groups')
@ApiBearerAuth()
@Controller('groups')
export class GroupsController {
  constructor(private readonly groups: GroupsService) {}

  @Post()
  @ApiCreatedResponse({ type: GroupView, description: 'Idempotent on the client-generated id.' })
  create(@CurrentUser() u: AuthUser, @Body() dto: CreateGroupDto): Promise<GroupView> {
    return this.groups.create(u.userId, dto);
  }

  @Get()
  @ApiOkResponse({ type: [GroupSummaryView] })
  list(@CurrentUser() u: AuthUser): Promise<GroupSummaryView[]> {
    return this.groups.list(u.userId);
  }

  @Get(':groupId')
  @ApiOkResponse({ type: GroupView })
  get(@CurrentUser() u: AuthUser, @Param('groupId', ParseUUIDPipe) groupId: string): Promise<GroupView> {
    return this.groups.get(u.userId, groupId);
  }

  @Patch(':groupId')
  @ApiOkResponse({ type: GroupView })
  update(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Body() dto: UpdateGroupDto,
  ): Promise<GroupView> {
    return this.groups.update(u.userId, groupId, dto);
  }

  @Delete(':groupId')
  @HttpCode(204)
  @ApiNoContentResponse({ description: 'Soft delete (owner only).' })
  remove(@CurrentUser() u: AuthUser, @Param('groupId', ParseUUIDPipe) groupId: string): Promise<void> {
    return this.groups.remove(u.userId, groupId);
  }

  @Post(':groupId/members')
  @ApiCreatedResponse({ type: MemberView, description: 'Adds a placeholder member to claim later through an invite.' })
  addMember(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Body() dto: AddMemberDto,
  ): Promise<MemberView> {
    return this.groups.addPlaceholder(u.userId, groupId, dto);
  }

  @Patch(':groupId/members/:memberId')
  @ApiOkResponse({ type: MemberView })
  updateMember(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('memberId', ParseUUIDPipe) memberId: string,
    @Body() dto: UpdateMemberDto,
  ): Promise<MemberView> {
    return this.groups.updateRole(u.userId, groupId, memberId, dto);
  }

  @Delete(':groupId/members/:memberId')
  @HttpCode(204)
  @ApiNoContentResponse({ description: 'Remove a member (admin) or leave (yourself). Balance must be zero.' })
  removeMember(
    @CurrentUser() u: AuthUser,
    @Param('groupId', ParseUUIDPipe) groupId: string,
    @Param('memberId', ParseUUIDPipe) memberId: string,
  ): Promise<void> {
    return this.groups.removeMember(u.userId, groupId, memberId);
  }

  @Get(':groupId/balances')
  @ApiOkResponse({ type: BalancesView, description: 'Computed from expenses and settlements on every read.' })
  balances(@CurrentUser() u: AuthUser, @Param('groupId', ParseUUIDPipe) groupId: string): Promise<BalancesView> {
    return this.groups.balances(u.userId, groupId);
  }
}
