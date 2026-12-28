import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { IsIn, IsInt, IsOptional, IsUUID, Max, Min, ValidateIf } from 'class-validator';

export class CreateInviteDto {
  @ApiProperty({ enum: ['friend', 'group'] })
  @IsIn(['friend', 'group'])
  kind: 'friend' | 'group';

  @ApiPropertyOptional({ description: 'Required for group invites.' })
  @ValidateIf((o: CreateInviteDto) => o.kind === 'group')
  @IsUUID()
  groupId?: string;

  @ApiPropertyOptional({ description: 'Placeholder member the invitee will claim (single use).' })
  @IsOptional()
  @IsUUID()
  memberId?: string;

  @ApiPropertyOptional({ description: 'Hours until expiry (default INVITE_TTL_HOURS, max 30 days).' })
  @IsOptional()
  @IsInt()
  @Min(1)
  @Max(720)
  ttlHours?: number;

  @ApiPropertyOptional({ description: 'How many people can use it (default 1 for placeholders, 25 otherwise).' })
  @IsOptional()
  @IsInt()
  @Min(1)
  @Max(100)
  maxUses?: number;
}

export class InviteCreatedView {
  @ApiProperty() id: string;
  @ApiProperty({ description: 'Shown once; only its hash is stored.' }) token: string;
  @ApiProperty() url: string;
  @ApiProperty() expiresAt: string;
  @ApiProperty() maxUses: number;
}

export class InvitePreviewView {
  @ApiProperty({ enum: ['friend', 'group'] }) kind: string;
  @ApiProperty() inviterName: string;
  @ApiProperty({ nullable: true, type: String }) groupName: string | null;
  @ApiProperty({ nullable: true, type: String }) placeholderName: string | null;
  @ApiProperty() expiresAt: string;
  @ApiProperty() valid: boolean;
}

export class InviteAcceptedView {
  @ApiProperty({ enum: ['friend', 'group'] }) kind: string;
  @ApiProperty({ nullable: true, type: String }) groupId: string | null;
  @ApiProperty({ nullable: true, type: String }) memberId: string | null;
  @ApiProperty({ nullable: true, type: String }) friendUserId: string | null;
  @ApiProperty() alreadyAccepted: boolean;
}
