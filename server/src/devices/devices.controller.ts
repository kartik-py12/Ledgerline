import { Body, Controller, Delete, HttpCode, Post } from '@nestjs/common';
import { ApiBearerAuth, ApiNoContentResponse, ApiProperty, ApiTags } from '@nestjs/swagger';
import { IsIn, IsString, Length } from 'class-validator';
import { AuthUser, CurrentUser } from '../common/auth.decorators';
import { NotificationsService } from '../notifications/notifications.service';

export class RegisterDeviceDto {
  @ApiProperty({ description: 'FCM registration token.' })
  @IsString()
  @Length(10, 4096)
  token: string;

  @ApiProperty({ enum: ['android', 'wear', 'ios', 'web'] })
  @IsIn(['android', 'wear', 'ios', 'web'])
  platform: 'android' | 'wear' | 'ios' | 'web';
}

export class UnregisterDeviceDto {
  @ApiProperty()
  @IsString()
  @Length(10, 4096)
  token: string;
}

@ApiTags('devices')
@ApiBearerAuth()
@Controller('devices')
export class DevicesController {
  constructor(private readonly notifications: NotificationsService) {}

  @Post()
  @HttpCode(204)
  @ApiNoContentResponse({ description: 'Registers this device for push (shared-expense events only).' })
  register(@CurrentUser() u: AuthUser, @Body() dto: RegisterDeviceDto): Promise<void> {
    return this.notifications.registerDevice(u.userId, dto.token, dto.platform);
  }

  @Delete()
  @HttpCode(204)
  @ApiNoContentResponse()
  unregister(@CurrentUser() u: AuthUser, @Body() dto: UnregisterDeviceDto): Promise<void> {
    return this.notifications.unregisterDevice(u.userId, dto.token);
  }
}
