import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { Type } from 'class-transformer';
import {
  ArrayMaxSize,
  ArrayMinSize,
  IsArray,
  IsBoolean,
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
  ValidateNested,
} from 'class-validator';
import { NoLongDigitRuns } from '../common/validators';
import { MAX_TOTAL_PAISE, SPLIT_TYPES, SplitType } from '../domain/split';

export const DATE_ONLY = /^\d{4}-\d{2}-\d{2}$/;

export class ShareInputDto {
  @ApiProperty()
  @IsUUID()
  memberId: string;

  @ApiPropertyOptional({
    description: 'exact: paise; percent: basis points (3333 = 33.33%); shares: integer weight; equal: omit.',
  })
  @IsOptional()
  @IsInt()
  @Min(0)
  @Max(MAX_TOTAL_PAISE)
  value?: number;
}

export class PayerInputDto {
  @ApiProperty()
  @IsUUID()
  memberId: string;

  @ApiProperty({ description: 'Paise this member paid.' })
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  paidPaise: number;
}

export class CreateExpenseDto {
  @ApiProperty({ description: 'Client-generated UUID (idempotency key).' })
  @IsUUID()
  id: string;

  @ApiPropertyOptional({ description: 'The one member who paid the whole total. Give this or payers.' })
  @IsOptional()
  @IsUUID()
  payerMemberId?: string;

  @ApiPropertyOptional({ type: [PayerInputDto], description: 'Several payers; must sum to the total. Give this or payerMemberId.' })
  @IsOptional()
  @IsArray()
  @ArrayMinSize(1)
  @ArrayMaxSize(100)
  @ValidateNested({ each: true })
  @Type(() => PayerInputDto)
  payers?: PayerInputDto[];

  @ApiProperty({ example: 45000, description: 'Total in paise.' })
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  totalPaise: number;

  @ApiProperty({ example: 'Dinner at the shack' })
  @IsString()
  @Length(1, 120)
  @NoLongDigitRuns()
  description: string;

  @ApiPropertyOptional({ example: 'food' })
  @IsOptional()
  @IsString()
  @Length(1, 40)
  @NoLongDigitRuns()
  category?: string;

  @ApiProperty({ example: '2026-12-28' })
  @Matches(DATE_ONLY)
  @IsISO8601({ strict: true })
  date: string;

  @ApiProperty({ enum: SPLIT_TYPES })
  @IsIn(SPLIT_TYPES as unknown as string[])
  splitType: SplitType;

  @ApiProperty({
    type: [ShareInputDto],
    description: 'Participants in stable order; remainder paise go to the first ones listed.',
  })
  @IsArray()
  @ArrayMinSize(1)
  @ArrayMaxSize(100)
  @ValidateNested({ each: true })
  @Type(() => ShareInputDto)
  shares: ShareInputDto[];
}

export class UpdateExpenseDto {
  @ApiProperty({ description: 'Version you last read; stale versions get 409 version_conflict.' })
  @IsInt()
  @Min(1)
  version: number;

  @ApiPropertyOptional({ description: 'Single payer of the whole (new) total.' })
  @IsOptional()
  @IsUUID()
  payerMemberId?: string;

  @ApiPropertyOptional({ type: [PayerInputDto], description: 'Replace the payers; must sum to the total.' })
  @IsOptional()
  @IsArray()
  @ArrayMinSize(1)
  @ArrayMaxSize(100)
  @ValidateNested({ each: true })
  @Type(() => PayerInputDto)
  payers?: PayerInputDto[];

  @ApiPropertyOptional()
  @IsOptional()
  @IsInt()
  @Min(1)
  @Max(MAX_TOTAL_PAISE)
  totalPaise?: number;

  @ApiPropertyOptional()
  @IsOptional()
  @IsString()
  @Length(1, 120)
  @NoLongDigitRuns()
  description?: string;

  @ApiPropertyOptional({ nullable: true, type: String })
  @IsOptional()
  @ValidateIf((_o, v) => v !== null)
  @IsString()
  @Length(1, 40)
  @NoLongDigitRuns()
  category?: string | null;

  @ApiPropertyOptional()
  @IsOptional()
  @Matches(DATE_ONLY)
  @IsISO8601({ strict: true })
  date?: string;

  @ApiPropertyOptional({ enum: SPLIT_TYPES })
  @IsOptional()
  @IsIn(SPLIT_TYPES as unknown as string[])
  splitType?: SplitType;

  @ApiPropertyOptional({ type: [ShareInputDto] })
  @IsOptional()
  @IsArray()
  @ArrayMinSize(1)
  @ArrayMaxSize(100)
  @ValidateNested({ each: true })
  @Type(() => ShareInputDto)
  shares?: ShareInputDto[];
}

export class ListExpensesQuery {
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

  @ApiPropertyOptional({ description: 'Include soft-deleted expenses.' })
  @IsOptional()
  @Type(() => String)
  @IsIn(['true', 'false'])
  includeDeleted?: 'true' | 'false';

  @ApiPropertyOptional({
    description:
      'Deprecated: use changedAfter. Only expenses changed after this ISO time (includes deleted ones). ' +
      'A time cursor can skip changes that commit late or share a timestamp.',
    deprecated: true,
  })
  @IsOptional()
  @IsISO8601()
  updatedSince?: string;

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

export class CreateCommentDto {
  @ApiProperty()
  @IsUUID()
  id: string;

  @ApiProperty()
  @IsString()
  @Length(1, 500)
  @NoLongDigitRuns()
  body: string;
}

export class ShareView {
  @ApiProperty() memberId: string;
  @ApiProperty({ nullable: true, type: Number }) value: number | null;
  @ApiProperty() sharePaise: number;
}

export class PayerView {
  @ApiProperty() memberId: string;
  @ApiProperty() paidPaise: number;
}

export class ExpenseView {
  @ApiProperty() id: string;
  @ApiProperty() groupId: string;
  @ApiProperty({ nullable: true, type: String, description: 'Set when one member paid the whole total.' })
  payerMemberId: string | null;
  @ApiProperty({ type: [PayerView] }) payers: PayerView[];
  @ApiProperty() totalPaise: number;
  @ApiProperty() description: string;
  @ApiProperty({ nullable: true, type: String }) category: string | null;
  @ApiProperty() date: string;
  @ApiProperty({ enum: SPLIT_TYPES }) splitType: string;
  @ApiProperty({ type: [ShareView] }) shares: ShareView[];
  @ApiProperty() version: number;
  @ApiProperty({ description: 'Sync cursor value of this row\'s last change (see changedAfter).' }) changeSeq: number;
  @ApiProperty() createdBy: string;
  @ApiProperty() createdAt: string;
  @ApiProperty() updatedAt: string;
  @ApiProperty({ nullable: true, type: String }) deletedAt: string | null;
}

export class CommentView {
  @ApiProperty() id: string;
  @ApiProperty() expenseId: string;
  @ApiProperty() authorId: string;
  @ApiProperty() authorName: string;
  @ApiProperty() body: string;
  @ApiProperty() createdAt: string;
}

export class DeleteQuery {
  @ApiPropertyOptional({ description: 'If given, must match the current version.' })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(1)
  version?: number;
}

export class BoolFlag {
  @IsBoolean() value: boolean;
}
