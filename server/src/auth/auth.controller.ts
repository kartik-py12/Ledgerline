import { Body, Controller, HttpCode, Post } from '@nestjs/common';
import { ApiNoContentResponse, ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { Public } from '../common/auth.decorators';
import { AuthRateLimited } from '../common/rate-limit';
import { AuthService, GoogleSignInDto, RefreshDto, SignInView, TokenPairView } from './auth.service';

@ApiTags('auth')
@Public()
@AuthRateLimited()
@Controller('auth')
export class AuthController {
  constructor(private readonly auth: AuthService) {}

  @Post('google')
  @HttpCode(200)
  @ApiOkResponse({ type: SignInView, description: 'Signs in (or up) with a Google ID token.' })
  signIn(@Body() dto: GoogleSignInDto): Promise<SignInView> {
    return this.auth.signInWithGoogle(dto);
  }

  @Post('refresh')
  @HttpCode(200)
  @ApiOkResponse({ type: TokenPairView, description: 'Rotates the refresh token. Reusing an old one revokes the session.' })
  refresh(@Body() dto: RefreshDto): Promise<TokenPairView> {
    return this.auth.refresh(dto.refreshToken);
  }

  @Post('logout')
  @HttpCode(204)
  @ApiNoContentResponse()
  logout(@Body() dto: RefreshDto): Promise<void> {
    return this.auth.logout(dto.refreshToken);
  }
}
