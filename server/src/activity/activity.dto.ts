import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { Type } from 'class-transformer';
import { IsInt, IsOptional, IsUUID, Max, Min } from 'class-validator';

export class ActivityQuery {
  @ApiPropertyOptional({ description: 'Only this group.' })
  @IsOptional()
  @IsUUID()
  groupId?: string;

  @ApiPropertyOptional({ description: 'Cursor: return items with id below this.' })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(1)
  before?: number;

  @ApiPropertyOptional({ default: 50 })
  @IsOptional()
  @Type(() => Number)
  @IsInt()
  @Min(1)
  @Max(200)
  limit?: number;
}

export class ActivityItemView {
  @ApiProperty() id: number;
  @ApiProperty({ nullable: true, type: String }) groupId: string | null;
  @ApiProperty({ example: 'expense.created' }) type: string;
  @ApiProperty() actorId: string;
  @ApiProperty() actorName: string;
  @ApiProperty({ nullable: true, type: String }) entityId: string | null;
  @ApiProperty({ type: 'object', additionalProperties: true }) summary: Record<string, unknown>;
  @ApiProperty() createdAt: string;
}

export class AuditEntryView {
  @ApiProperty() id: number;
  @ApiProperty() actorId: string;
  @ApiProperty() actorName: string;
  @ApiProperty({ example: 'update' }) action: string;
  @ApiProperty({ type: 'object', additionalProperties: true, nullable: true }) before: Record<string, unknown> | null;
  @ApiProperty({ type: 'object', additionalProperties: true, nullable: true }) after: Record<string, unknown> | null;
  @ApiProperty() createdAt: string;
}
