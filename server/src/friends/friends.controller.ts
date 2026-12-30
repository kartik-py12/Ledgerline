import { Controller, Delete, Get, HttpCode, Param, ParseUUIDPipe } from '@nestjs/common';
import { ApiBearerAuth, ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { FriendsService, FriendView } from './friends.service';

@ApiTags('friends')
@ApiBearerAuth()
@Controller('friends')
export class FriendsController {
  constructor(private readonly friends: FriendsService) {}

  @Get()
  @ApiOkResponse({ type: [FriendView] })
  list(@CurrentUser() u: AuthUser): Promise<FriendView[]> {
    return this.friends.list(u.userId);
  }

  @Delete(':userId')
  @HttpCode(204)
  @ApiNoContentResponse()
  remove(@CurrentUser() u: AuthUser, @Param('userId', ParseUUIDPipe) friendId: string): Promise<void> {
    return this.friends.remove(u.userId, friendId);
  }
}
