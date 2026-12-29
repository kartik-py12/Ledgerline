import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { Type } from 'class-transformer';
import {
  IsIn,
  IsInt,
  IsISO8601,
  IsOptional,
  IsString,
  IsUUID,
  Length,
  Matches,
  Max,
  Min,
  ValidateIf,
} from 'class-validator';
import { NoLongDigitRuns } from '../common/validators';
import { MAX_TOTAL_PAISE } from '../domain/split';
import { DATE_ONLY } from '../expenses/expenses.dto';

export const METHODS = ['upi', 'cash', 'other'] as const;
export type Method = (typeof METHODS)[number];

export class CreateSettlementDto {
  @ApiProperty({ description: 'Client-generated UUID (idempotency key).' })
  @IsUUID()
  id: string;

  @ApiProperty({ description: 'Member who paid.' })
  @IsUUID()
  fromMemberId: string;

  @ApiProperty({ description: 'Member who received the money.' })
  @IsUUID()
  toMemberId: string;

  @ApiProperty({ example: 25000, description: 'Amount in paise.' })
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  amountPaise: number;

  @ApiProperty({ enum: METHODS })
  @IsIn(METHODS as unknown as string[])
  method: Method;

  @ApiPropertyOptional({ example: 'Paid back for dinner', description: 'Never put a UTR or account number here.' })
  @IsOptional()
  @IsString()
  @Length(1, 140)
  @NoLongDigitRuns()
  note?: string;

  @ApiPropertyOptional({ example: '2026-12-28', description: 'Defaults to today in India.' })
  @IsOptional()
  @Matches(DATE_ONLY)
  @IsISO8601({ strict: true })
  date?: string;
}

export class UpdateSettlementDto {
  @ApiProperty({ description: 'Version you last read; stale versions get 409 version_conflict.' })
  @IsInt()
  @Min(1)
  version: number;

  @ApiPropertyOptional()
  @IsOptional()
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  amountPaise?: number;

  @ApiPropertyOptional({ enum: METHODS })
  @IsOptional()
  @IsIn(METHODS as unknown as string[])
  method?: Method;

  @ApiPropertyOptional({ nullable: true, type: String })
  @IsOptional()
  @ValidateIf((_o, v) => v !== null)
  @IsString()
  @Length(1, 140)
  @NoLongDigitRuns()
  note?: string | null;

  @ApiPropertyOptional()
  @IsOptional()
  @Matches(DATE_ONLY)
  @IsISO8601({ strict: true })
  date?: string;
}

export class ListSettlementsQuery {
  @ApiPropertyOptional({ default: 50 })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(1)
  @Max(200)
  limit?: number;

  @ApiPropertyOptional({ default: 0 })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(0)
  offset?: number;

  @ApiPropertyOptional({ description: 'Include soft-deleted settlements.' })
  @IsOptional()
  @IsIn(['true', 'false'])
  includeDeleted?: 'true' | 'false';

  @ApiPropertyOptional({
    description:
      'Sync cursor: only rows whose changeSeq is greater than this, oldest change first, deleted rows included. ' +
      'Start at 0 and keep the largest changeSeq you have seen. changeSeq values are handed out in commit order ' +
      'per group, so this never skips a change. Not combinable with offset or updatedSince.',
    minimum: 0,
  })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(0)
  changedAfter?: number;
}

export class SettlementView {
  @ApiProperty() id: string;
  @ApiProperty() groupId: string;
  @ApiProperty() fromMemberId: string;
  @ApiProperty() toMemberId: string;
  @ApiProperty() amountPaise: number;
  @ApiProperty({ enum: METHODS }) method: string;
  @ApiProperty({ nullable: true, type: String }) note: string | null;
  @ApiProperty() date: string;
  @ApiProperty() version: number;
  @ApiProperty({ description: 'Sync cursor value of this row\'s last change (see changedAfter).' }) changeSeq: number;
  @ApiProperty() createdBy: string;
  @ApiProperty() createdAt: string;
  @ApiProperty() updatedAt: string;
  @ApiProperty({ nullable: true, type: String }) deletedAt: string | null;
}

export class SettleUpQuery {
  @ApiProperty({ description: 'Member you are paying.' })
  @IsUUID()
  toMemberId: string;

  @ApiPropertyOptional({ description: 'Paise; defaults to what the balances say you owe this member.' })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  amountPaise?: number;

  @ApiPropertyOptional({ description: 'Shown in the UPI app; defaults to "Ledgerline: <group name>".' })
  @IsOptional()
  @IsString()
  @Length(1, 50)
  @NoLongDigitRuns()
  note?: string;
}

export class SettleUpLinkView {
  @ApiProperty({ example: 'upi://pay?pa=chai.wala@okaxis&pn=Asha%20Verma&am=250.00&tn=Ledgerline%3A%20Goa&cu=INR' })
  upiUrl: string;
  @ApiProperty() fromMemberId: string;
  @ApiProperty() toMemberId: string;
  @ApiProperty() payeeName: string;
  @ApiProperty() amountPaise: number;
  @ApiProperty() note: string;
  @ApiProperty({
    description:
      'The server never moves money. Open upiUrl in your own UPI app, then record the payment with POST /groups/{groupId}/settlements.',
  })
  instructions: string;
}
