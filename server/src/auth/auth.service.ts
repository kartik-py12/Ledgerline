import { ApiProperty, ApiPropertyOptional } from '@nestjs/swagger';
import { HttpException, Inject, Injectable } from '@nestjs/common';
import { IsOptional, IsString, Length } from 'class-validator';
import { GOOGLE_VERIFIER, GoogleTokenVerifier } from './google-verifier';
import { TokenPair, TokensService } from './tokens.service';
import { UsersService } from '../users/users.service';
import { MeView } from '../users/users.dto';
import { InvitesService } from '../invites/invites.service';
import { InviteAcceptedView } from '../invites/invites.dto';

export class GoogleSignInDto {
  @ApiProperty({ description: 'Google ID token from Credential Manager / Google Sign-In.' })
  @IsString()
  @Length(10, 4096)
  idToken: string;

  @ApiPropertyOptional({ description: 'Invite token from a link; accepted right after sign-up (claims a placeholder).' })
  @IsOptional()
  @IsString()
  @Length(10, 200)
  inviteToken?: string;
}

export class RefreshDto {
  @ApiProperty()
  @IsString()
  @Length(10, 200)
  refreshToken: string;
}

export class TokenPairView implements TokenPair {
  @ApiProperty() accessToken: string;
  @ApiProperty({ description: 'Seconds.' }) accessTokenExpiresIn: number;
  @ApiProperty({ description: 'Opaque, rotating; single use.' }) refreshToken: string;
  @ApiProperty() refreshTokenExpiresAt: string;
}

export class InviteOutcomeView {
  @ApiProperty() accepted: boolean;
  @ApiPropertyOptional({ type: InviteAcceptedView }) result?: InviteAcceptedView;
  @ApiPropertyOptional({ description: 'Error code when the invite could not be used (sign-in still succeeds).' })
  errorCode?: string;
}

export class SignInView {
  @ApiProperty({ type: MeView }) user: MeView;
  @ApiProperty({ description: 'True on first sign-in.' }) created: boolean;
  @ApiProperty({ type: TokenPairView }) tokens: TokenPairView;
  @ApiPropertyOptional({ type: InviteOutcomeView }) invite?: InviteOutcomeView;
}

@Injectable()
export class AuthService {
  constructor(
    @Inject(GOOGLE_VERIFIER) private readonly verifier: GoogleTokenVerifier,
    private readonly tokens: TokensService,
    private readonly users: UsersService,
    private readonly invites: InvitesService,
  ) {}

  async signInWithGoogle(dto: GoogleSignInDto): Promise<SignInView> {
    const identity = await this.verifier.verify(dto.idToken);
    const { user, created } = await this.users.upsertFromGoogle(identity);
    let invite: InviteOutcomeView | undefined;
    if (dto.inviteToken) {
      try {
        invite = { accepted: true, result: await this.invites.accept(dto.inviteToken, user.id) };
      } catch (err) {
        if (!(err instanceof HttpException)) throw err;
        const body = err.getResponse() as { code?: string };
        invite = { accepted: false, errorCode: body.code ?? 'invite_failed' };
      }
    }
    const fresh = await this.users.get(user.id);
    return { user: UsersService.meView(fresh), created, tokens: await this.tokens.issue(user.id), invite };
  }

  refresh(refreshToken: string): Promise<TokenPair> {
    return this.tokens.rotate(refreshToken).then((r) => r.tokens);
  }

  logout(refreshToken: string): Promise<void> {
    return this.tokens.revoke(refreshToken);
  }
}
