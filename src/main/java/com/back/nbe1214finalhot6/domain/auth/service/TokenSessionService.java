package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.IssuedRefreshToken;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginResponse;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 로그인을 시작하고, 이어 가고, 끝낸다. 액세스 토큰과 리프레시 토큰을 함께 다룬다.
 *
 * <p>트랜잭션을 열지 않는다. {@link RefreshTokenService#rotate}는 자기 트랜잭션에서 실행돼야 한다.
 */
@Service
@RequiredArgsConstructor
public class TokenSessionService {

  private final RefreshTokenService refreshTokenService;
  private final JwtProvider jwtProvider;

  /** 새 액세스 토큰(응답 본문)과 새 리프레시 토큰(쿠키). */
  public record Session(LoginResponse response, IssuedRefreshToken refreshToken) {}

  /**
   * 로그인에 성공한 직후 리프레시 토큰을 발급한다.
   *
   * @param previousToken 같은 브라우저에 남아 있던 토큰. 새 쿠키가 덮어쓰므로 그 로그인은 폐기한다. 없으면 null
   */
  public IssuedRefreshToken start(LoginResponse login, String previousToken) {
    end(previousToken);
    return refreshTokenService.issue(jwtProvider.parse(login.accessToken()).userId());
  }

  /**
   * 리프레시 토큰으로 새 토큰 두 개를 만든다. 역할은 DB 의 현재 값이다.
   *
   * @throws BusinessException 토큰이 없거나 쓸 수 없음(COM-006), 만료(COM-007)
   */
  public Session refresh(String refreshToken) {
    if (refreshToken == null) {
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }
    RefreshTokenService.Rotated rotated = refreshTokenService.rotate(refreshToken);
    String accessToken =
        jwtProvider.createAccessToken(rotated.userId(), rotated.role(), rotated.issuedAt());
    return new Session(
        LoginResponse.bearer(accessToken, jwtProvider.accessTokenExpiresInSeconds()),
        rotated.refreshToken());
  }

  /** 그 로그인의 리프레시 토큰을 모두 폐기한다. 토큰이 없거나 모르는 값이면 아무것도 하지 않는다. */
  public void end(String refreshToken) {
    if (refreshToken != null) {
      refreshTokenService.revoke(refreshToken);
    }
  }
}
