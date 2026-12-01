package com.back.nbe1214finalhot6.domain.auth.security;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.auth.jwt.TokenClaims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authorization: Bearer 토큰을 확인해서 인증 정보를 만든다.
 *
 * <p>토큰이 없으면 익명으로 그냥 통과시킨다(로그인·가입처럼 열린 경로를 위해). 토큰이 잘못됐어도 여기서 막지 않고 에러 코드만 요청에 남긴다. 인증이
 * 필요한 경로에서 {@code RestAuthenticationEntryPoint}가 그 코드로 응답하므로, 열린 경로에 만료된 토큰을 들고 와도 요청이 거절되지 않는다.
 *
 * <p>토큰이 유효해도 막아야 하는 계정이면 인증을 만들지 않고 이유를 남긴다: 탈퇴한 회원은 AUTH-004(401), 간편 비밀번호가
 * 잠긴 회원은 AUTH-006(409). 토큰은 만료(30분)까지 유효하므로, 탈퇴하거나 잠긴 직후에도 막으려고 매 요청 DB 에서
 * 확인한다({@link AccountBlockCheck}).
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  /** 토큰이 잘못됐을 때 남기는 요청 속성. 값은 {@code ErrorCode}(COM-006 또는 COM-007)다. */
  public static final String AUTH_ERROR_ATTRIBUTE = "devpay.authError";

  private static final String BEARER_PREFIX = "Bearer ";

  private final JwtProvider jwtProvider;
  private final Function<TokenClaims, ErrorCode> blockReason;

  /** 계정 상태를 확인하지 않는다. */
  public JwtAuthenticationFilter(JwtProvider jwtProvider) {
    this(jwtProvider, claims -> null);
  }

  /** @param blockReason 토큰에서 꺼낸 값을 받아 요청을 막아야 하면 이유를, 아니면 null 을 돌려주는 확인 도구 */
  public JwtAuthenticationFilter(
      JwtProvider jwtProvider, Function<TokenClaims, ErrorCode> blockReason) {
    this.jwtProvider = jwtProvider;
    this.blockReason = blockReason;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header != null) {
      authenticate(request, header);
    }
    filterChain.doFilter(request, response);
  }

  private void authenticate(HttpServletRequest request, String header) {
    if (!header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      request.setAttribute(AUTH_ERROR_ATTRIBUTE, CommonErrorCode.INVALID_TOKEN); // Basic 등 다른 방식
      return;
    }
    try {
      TokenClaims claims = jwtProvider.parse(header.substring(BEARER_PREFIX.length()).trim());
      ErrorCode blocked = blockReason.apply(claims);
      if (blocked != null) {
        request.setAttribute(AUTH_ERROR_ATTRIBUTE, blocked);
        return;
      }
      UsernamePasswordAuthenticationToken authentication =
          UsernamePasswordAuthenticationToken.authenticated(
              new AuthUser(claims.userId(), claims.role()),
              null,
              List.of(new SimpleGrantedAuthority("ROLE_" + claims.role().name())));
      SecurityContext context = SecurityContextHolder.createEmptyContext();
      context.setAuthentication(authentication);
      SecurityContextHolder.setContext(context);
    } catch (BusinessException e) {
      request.setAttribute(AUTH_ERROR_ATTRIBUTE, e.getErrorCode());
    }
  }
}
