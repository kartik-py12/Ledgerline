import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { IsBoolean, IsIn, IsInt, IsOptional, IsString, IsUUID, Length, Min } from 'class-validator';
import { NoLongDigitRuns } from '../common/validators';

export class CreateGroupDto {
  @ApiProperty({ description: 'Client-generated UUID; retrying with the same id and body is safe.' })
  @IsUUID()
  id: string;

  @ApiProperty({ example: 'Goa trip' })
  @IsString()
  @Length(1, 80)
  @NoLongDigitRuns()
  name: string;

  @ApiPropertyOptional({ default: true })
  @IsOptional()
  @IsBoolean()
  simplifyDebts?: boolean;
}

export class UpdateGroupDto {
  @ApiProperty({ description: 'Version you last read; stale versions get 409 version_conflict.' })
  @IsInt()
  @Min(1)
  version: number;

  @ApiPropertyOptional()
  @IsOptional()
  @IsString()
  @Length(1, 80)
  @NoLongDigitRuns()
  name?: string;

  @ApiPropertyOptional()
  @IsOptional()
  @IsBoolean()
  simplifyDebts?: boolean;
}

export class AddMemberDto {
  @ApiProperty({ description: 'Client-generated UUID for the new member (idempotency key).' })
  @IsUUID()
  id: string;

  @ApiProperty({ description: 'Placeholder name for someone not on Ledgerline yet; they claim it via an invite.', example: 'Rohan' })
  @IsString()
  @Length(1, 60)
  @NoLongDigitRuns()
  displayName: string;
}

export class UpdateMemberDto {
  @ApiProperty({ enum: ['admin', 'member'] })
  @IsIn(['admin', 'member'])
  role: 'admin' | 'member';
}

export class MemberView {
  @ApiProperty() id: string;
  @ApiProperty({ nullable: true, type: String }) userId: string | null;
  @ApiProperty() displayName: string;
  @ApiProperty({ nullable: true, type: String }) avatarUrl: string | null;
  @ApiProperty({ enum: ['owner', 'admin', 'member'] }) role: string;
  @ApiProperty({ description: 'Not yet claimed by a signed-in user.' }) placeholder: boolean;
  @ApiProperty() active: boolean;
  @ApiProperty({ description: 'Has a visible UPI ID, so a settle-up link can be made.' }) upiAvailable: boolean;
  @ApiProperty() position: number;
}

export class GroupView {
  @ApiProperty() id: string;
  @ApiProperty() name: string;
  @ApiProperty() currency: string;
  @ApiProperty() simplifyDebts: boolean;
  @ApiProperty() version: number;
  @ApiProperty() createdAt: string;
  @ApiProperty() updatedAt: string;
  @ApiProperty() myMemberId: string;
  @ApiProperty() myRole: string;
  @ApiProperty({ type: [MemberView] }) members: MemberView[];
}

export class GroupSummaryView {
  @ApiProperty() id: string;
  @ApiProperty() name: string;
  @ApiProperty() currency: string;
  @ApiProperty() simplifyDebts: boolean;
  @ApiProperty() version: number;
  @ApiProperty() memberCount: number;
  @ApiProperty() myMemberId: string;
  @ApiProperty({ description: 'Positive: the group owes you. Negative: you owe.' }) myNetPaise: number;
  @ApiProperty() updatedAt: string;
}

export class TransferView {
  @ApiProperty() fromMemberId: string;
  @ApiProperty() toMemberId: string;
  @ApiProperty() amountPaise: number;
}

export class MemberBalanceView {
  @ApiProperty() memberId: string;
  @ApiProperty() displayName: string;
  @ApiProperty() netPaise: number;
}

export class BalancesView {
  @ApiProperty() groupId: string;
  @ApiProperty({ description: 'True when transfers are the simplified (min cash flow) set.' }) simplified: boolean;
  @ApiProperty({ type: [MemberBalanceView] }) members: MemberBalanceView[];
  @ApiProperty({ type: [TransferView], description: 'Suggested payments to settle the group.' })
  transfers: TransferView[];
  @ApiProperty({ type: [TransferView], description: 'Raw pairwise debts before simplification.' })
  pairwise: TransferView[];
}
