import { Body, Controller, Delete, Get, HttpCode, Param, ParseUUIDPipe, Post } from '@nestjs/common';
import { ApiBearerAuth, ApiCreatedResponse, ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser, Public } from '../common/auth.decorators';
import { AuthRateLimited } from '../common/rate-limit';
import { InviteTokenParam } from './invite-token.param';
import { CreateInviteDto, InviteAcceptedView, InviteCreatedView, InvitePreviewView } from './invites.dto';
import { InvitesService } from './invites.service';

@ApiTags('invites')
@Controller('invites')
export class InvitesController {
  constructor(private readonly invites: InvitesService) {}

  @Post()
  @ApiBearerAuth()
  @ApiCreatedResponse({ type: InviteCreatedView, description: 'Friend or group invite link. The token is shown once.' })
  create(@CurrentUser() u: AuthUser, @Body() dto: CreateInviteDto): Promise<InviteCreatedView> {
    return this.invites.create(u.userId, dto);
  }

  @Get(':token')
  @Public()
  @AuthRateLimited()
  @ApiOkResponse({ type: InvitePreviewView, description: 'Public preview so the app can show who invited you.' })
  preview(@Param() p: InviteTokenParam): Promise<InvitePreviewView> {
    return this.invites.preview(p.token);
  }

  @Post(':token/accept')
  @HttpCode(200)
  @ApiBearerAuth()
  @AuthRateLimited()
  @ApiOkResponse({ type: InviteAcceptedView })
  accept(@CurrentUser() u: AuthUser, @Param() p: InviteTokenParam): Promise<InviteAcceptedView> {
    return this.invites.accept(p.token, u.userId);
  }

  @Delete('by-id/:inviteId')
  @HttpCode(204)
  @ApiBearerAuth()
  @ApiNoContentResponse({ description: 'Revokes an invite you created.' })
  revoke(@CurrentUser() u: AuthUser, @Param('inviteId', ParseUUIDPipe) inviteId: string): Promise<void> {
    return this.invites.revoke(u.userId, inviteId);
  }
}
