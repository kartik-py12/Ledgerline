import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { IsBoolean, IsOptional, IsString, IsUrl, Length, Matches, ValidateIf } from 'class-validator';
import { NoLongDigitRuns } from '../common/validators';
import { VPA_PATTERN } from '../domain/upi';

export class UpdateProfileDto {
  @ApiPropertyOptional({ example: 'Asha Verma' })
  @IsOptional()
  @IsString()
  @Length(1, 60)
  @NoLongDigitRuns()
  name?: string;

  @ApiPropertyOptional({ nullable: true, example: 'https://example.com/a.png' })
  @IsOptional()
  @ValidateIf((_o, v) => v !== null)
  @IsUrl({ protocols: ['https'], require_protocol: true })
  @Length(1, 500)
  avatarUrl?: string | null;

  @ApiPropertyOptional({
    nullable: true,
    example: 'asha.verma@okaxis',
    description: 'UPI ID the user chooses to show to group members for settle-up. Optional.',
  })
  @IsOptional()
  @ValidateIf((_o, v) => v !== null)
  @IsString()
  @Matches(VPA_PATTERN, { message: 'upiVpa must look like name@bank' })
  upiVpa?: string | null;

  @ApiPropertyOptional({ description: 'Show upiVpa to people you share a group with.' })
  @IsOptional()
  @IsBoolean()
  upiVisible?: boolean;
}

export class MeView {
  @ApiProperty() id: string;
  @ApiProperty() name: string;
  @ApiProperty({ nullable: true, type: String }) email: string | null;
  @ApiProperty({ nullable: true, type: String }) avatarUrl: string | null;
  @ApiProperty({ nullable: true, type: String }) upiVpa: string | null;
  @ApiProperty() upiVisible: boolean;
  @ApiProperty() createdAt: string;
}

export class PublicUserView {
  @ApiProperty() id: string;
  @ApiProperty() name: string;
  @ApiProperty({ nullable: true, type: String }) avatarUrl: string | null;
  @ApiProperty({ nullable: true, type: String, description: 'Only when the user chose to show it.' })
  upiVpa: string | null;
}
