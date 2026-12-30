import { ApiProperty } from '@nestjs/swagger';
import { Matches } from 'class-validator';

export class InviteTokenParam {
  @ApiProperty({ description: 'Token from the invite link.' })
  @Matches(/^[A-Za-z0-9_-]{20,100}$/, { message: 'malformed invite token' })
  token: string;
}
