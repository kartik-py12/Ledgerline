import { Body, Controller, Get, Patch } from '@nestjs/common';
import { ApiBearerAuth, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { MeView, UpdateProfileDto } from './users.dto';
import { UsersService } from './users.service';

@ApiTags('me')
@ApiBearerAuth()
@Controller('me')
export class UsersController {
  constructor(private readonly users: UsersService) {}

  @Get()
  @ApiOkResponse({ type: MeView })
  async me(@CurrentUser() u: AuthUser): Promise<MeView> {
    return UsersService.meView(await this.users.get(u.userId));
  }

  @Patch()
  @ApiOkResponse({ type: MeView, description: 'Name, avatar, and an optional UPI ID you choose to show.' })
  async update(@CurrentUser() u: AuthUser, @Body() dto: UpdateProfileDto): Promise<MeView> {
    return UsersService.meView(await this.users.update(u.userId, dto));
  }
}
