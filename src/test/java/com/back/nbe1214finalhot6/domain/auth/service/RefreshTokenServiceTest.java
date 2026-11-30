package com.back.nbe1214finalhot6.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.IssuedRefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.RefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.repository.RefreshTokenRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.wallet.entity.Wallet;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/** 리프레시 토큰의 발급·교체·폐기를 실제 DB 로 확인한다. */
@IntegrationTest
class RefreshTokenServiceTest {

  @Autowired RefreshTokenService refreshTokenService;
  @MockitoSpyBean RefreshTokenRepository refreshTokenRepository;
  @Autowired UserRepository userRepository;
  @Autowired WalletRepository walletRepository;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;
  @Autowired TransactionTemplate transactionTemplate;

  // 로그인 API 를 부른 다른 테스트가 남긴 토큰 행이 있어도 개수 확인이 흔들리지 않게 시작 전에도 지운다
  @BeforeEach
  @AfterEach
  void cleanUp() {
    refreshTokenRepository.deleteAll();
    walletRepository.deleteAll();
    userRepository.deleteAll();
  }

  @Test
  @DisplayName("발급하면 원문이 아닌 SHA-256 해시만 저장하고, 유효 기간은 14일이다")
  void issue_storesHashOnly() {
    User user = saveUser("a@devpay.com", "01011110001");

    IssuedRefreshToken issued = refreshTokenService.issue(user.getId());

    RefreshToken saved = refreshTokenRepository.findAll().get(0);
    assertThat(saved.getTokenHash())
        .hasSize(64)
        .isEqualTo(RefreshTokenService.hash(issued.token()));
    assertThat(saved.getTokenHash()).isNotEqualTo(issued.token());
    assertThat(issued.token()).hasSizeGreaterThanOrEqualTo(43); // 32바이트를 base64 로 쓴 길이
    assertThat(issued.validity()).isEqualTo(Duration.ofDays(14));
    assertThat(saved.getExpiresAt()).isEqualTo(saved.getCreatedAt().plusDays(14));
    assertThat(saved.isRevoked()).isFalse();
    assertThat(issued.toString()).doesNotContain(issued.token());
  }

  @Test
  @DisplayName("재발급하면 새 토큰을 주고 쓴 토큰은 폐기하며, 같은 로그인(family)으로 이어진다")
  void rotate_replacesToken() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());

    RefreshTokenService.Rotated rotated = refreshTokenService.rotate(first.token());

    assertThat(rotated.userId()).isEqualTo(user.getId());
    assertThat(rotated.role()).isEqualTo(UserRole.USER);
    assertThat(rotated.refreshToken().token()).isNotEqualTo(first.token());

    RefreshToken old = find(first.token());
    RefreshToken next = find(rotated.refreshToken().token());
    assertThat(old.isRevoked()).isTrue();
    assertThat(next.isRevoked()).isFalse();
    assertThat(next.getFamilyId()).isEqualTo(old.getFamilyId());
  }

  // 목적: 재발급이 토큰을 발급할 때의 값이 아니라 DB 의 현재 역할을 읽는지 확인한다.
  @Test
  @DisplayName("재발급하면 DB 의 현재 역할이 반영된다")
  void rotate_reflectsCurrentRole() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());

    jdbcTemplate.update("update users set role = 'OWNER' where id = ?", user.getId());

    assertThat(refreshTokenService.rotate(first.token()).role()).isEqualTo(UserRole.OWNER);
  }

  // 쓴 토큰이 다시 오면 탈취로 보고, 그 로그인에서 이어진 최신 토큰까지 폐기한다
  @Test
  @DisplayName("이미 쓴 토큰을 다시 보내면 COM-006 이고 같은 로그인의 새 토큰도 폐기된다")
  void rotate_reuseRevokesFamily() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());
    IssuedRefreshToken second = refreshTokenService.rotate(first.token()).refreshToken();

    assertErrorCode(() -> refreshTokenService.rotate(first.token()), CommonErrorCode.INVALID_TOKEN);

    // 예외가 났어도 폐기는 저장되어 있어야 한다(롤백되면 안 된다)
    assertThat(find(second.token()).isRevoked()).isTrue();
    assertErrorCode(
        () -> refreshTokenService.rotate(second.token()), CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  @DisplayName("다른 기기(다른 로그인)의 토큰은 재사용 감지의 영향을 받지 않는다")
  void rotate_reuseDoesNotAffectOtherLogin() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken laptop = refreshTokenService.issue(user.getId());
    IssuedRefreshToken phone = refreshTokenService.issue(user.getId());
    refreshTokenService.rotate(laptop.token());

    assertErrorCode(
        () -> refreshTokenService.rotate(laptop.token()), CommonErrorCode.INVALID_TOKEN);

    assertThat(refreshTokenService.rotate(phone.token()).userId()).isEqualTo(user.getId());
  }

  @Test
  @DisplayName("14일이 지나면 COM-007 이고, 그 전까지는 재발급된다")
  void rotate_expires() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());

    clock.advance(Duration.ofDays(14).minusSeconds(1));
    IssuedRefreshToken second = refreshTokenService.rotate(first.token()).refreshToken();

    clock.advance(Duration.ofDays(14).plusSeconds(1)); // 두 번째 토큰 발급(= 14일 - 1초)부터 14일 + 1초
    assertErrorCode(
        () -> refreshTokenService.rotate(second.token()), CommonErrorCode.EXPIRED_TOKEN);
  }

  @Test
  @DisplayName("모르는 토큰은 COM-006 이다")
  void rotate_unknownToken() {
    assertErrorCode(
        () -> refreshTokenService.rotate("never-issued"), CommonErrorCode.INVALID_TOKEN);
  }

  @Test
  @DisplayName("탈퇴한 회원의 토큰은 재발급되지 않고 그 로그인이 폐기된다")
  void rotate_withdrawnUser() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());
    jdbcTemplate.update("update users set status = 'WITHDRAWN' where id = ?", user.getId());

    assertErrorCode(() -> refreshTokenService.rotate(first.token()), CommonErrorCode.INVALID_TOKEN);

    assertThat(find(first.token()).isRevoked()).isTrue();
  }

  // 같은 토큰으로 동시에 와도(여러 탭, 공격자) 한 요청만 성공하고, 나머지는 거절되며 그 로그인은 모두 폐기된다
  @Test
  @DisplayName("같은 토큰으로 동시에 재발급하면 한 요청만 성공하고 그 로그인은 모두 폐기된다")
  void rotate_concurrent() throws Exception {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());

    int threads = 8;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch go = new CountDownLatch(1);
    AtomicInteger success = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  await(go);
                  try {
                    refreshTokenService.rotate(first.token());
                    success.incrementAndGet();
                  } catch (BusinessException e) {
                    rejected.incrementAndGet();
                  }
                }));
      }
      await(ready);
      go.countDown();
      for (Future<?> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(success.get()).isEqualTo(1);
    assertThat(rejected.get()).isEqualTo(threads - 1);
    assertThat(refreshTokenRepository.findAll()).allMatch(RefreshToken::isRevoked);
  }

  @Test
  @DisplayName("로그아웃(revoke)하면 그 로그인의 토큰이 모두 폐기되고, 모르는 토큰은 조용히 넘어간다")
  void revoke() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());
    IssuedRefreshToken second = refreshTokenService.rotate(first.token()).refreshToken();
    IssuedRefreshToken other = refreshTokenService.issue(user.getId()); // 다른 기기

    refreshTokenService.revoke(second.token());
    refreshTokenService.revoke("never-issued"); // 예외 없음

    assertErrorCode(
        () -> refreshTokenService.rotate(second.token()), CommonErrorCode.INVALID_TOKEN);
    assertThat(refreshTokenService.rotate(other.token()).userId()).isEqualTo(user.getId());
  }

  @Test
  @DisplayName("revokeAll 은 그 회원의 모든 기기를 폐기하고 다른 회원은 건드리지 않는다")
  void revokeAll() {
    User a = saveUser("a@devpay.com", "01011110001");
    User b = saveUser("b@devpay.com", "01011110002");
    IssuedRefreshToken a1 = refreshTokenService.issue(a.getId());
    IssuedRefreshToken a2 = refreshTokenService.issue(a.getId());
    IssuedRefreshToken b1 = refreshTokenService.issue(b.getId());

    int revoked = refreshTokenService.revokeAll(a.getId());

    assertThat(revoked).isEqualTo(2);
    assertThat(find(a1.token()).isRevoked()).isTrue();
    assertThat(find(a2.token()).isRevoked()).isTrue();
    assertThat(find(b1.token()).isRevoked()).isFalse();
  }

  // 목적: 호출한 쪽이 롤백해도 탈취 판단으로 폐기한 것은 남는지 확인한다.
  @Test
  @DisplayName("바깥 트랜잭션이 롤백돼도 재사용 감지의 폐기는 남는다")
  void rotate_reuseSurvivesOuterRollback() {
    User user = saveUser("a@devpay.com", "01011110001");
    IssuedRefreshToken first = refreshTokenService.issue(user.getId());
    IssuedRefreshToken second = refreshTokenService.rotate(first.token()).refreshToken();

    assertErrorCode(
        () ->
            transactionTemplate.executeWithoutResult(
                status -> refreshTokenService.rotate(first.token())),
        CommonErrorCode.INVALID_TOKEN);

    assertThat(find(second.token()).isRevoked()).isTrue();
  }

  // 목적: 재발급이 아직 커밋되지 않았을 때 폐기 요청이 와도, 그 재발급으로 생기는 새 토큰까지 폐기되는지 확인한다.
  // 실제 rotate() 를 새 토큰을 저장한 직후(커밋 전)에 멈춰 두고 폐기 요청을 보낸다.
  @ParameterizedTest
  @EnumSource(RevokeRequest.class)
  @DisplayName("재발급이 끝나기 전에 온 폐기 요청은 기다렸다가 새 토큰까지 폐기한다")
  void revocationWaitsForRotation(RevokeRequest request) throws Exception {
    User user = saveUser("a@devpay.com", "01011110001");
    String used = refreshTokenService.issue(user.getId()).token();
    String current = refreshTokenService.rotate(used).refreshToken().token();
    CountDownLatch saved = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    pauseAfterSave(saved, finish);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> rotation = pool.submit(() -> refreshTokenService.rotate(current));
      await(saved);
      CountDownLatch requested = new CountDownLatch(1);
      Future<?> revocation =
          pool.submit(
              () -> {
                requested.countDown();
                switch (request) {
                  case REUSE_OF_USED_TOKEN ->
                      assertErrorCode(
                          () -> refreshTokenService.rotate(used), CommonErrorCode.INVALID_TOKEN);
                  case LOGOUT_WITH_USED_TOKEN -> refreshTokenService.revoke(used);
                  case LOGOUT_WITH_CURRENT_TOKEN -> refreshTokenService.revoke(current);
                  case REVOKE_ALL -> refreshTokenService.revokeAll(user.getId());
                }
              });
      await(requested);

      assertThatThrownBy(() -> revocation.get(500, TimeUnit.MILLISECONDS))
          .isInstanceOf(TimeoutException.class);
      finish.countDown();
      rotation.get(5, TimeUnit.SECONDS);
      revocation.get(5, TimeUnit.SECONDS);

      assertThat(refreshTokenRepository.findAll()).hasSize(3).allMatch(RefreshToken::isRevoked);
    } finally {
      finish.countDown();
      pool.shutdownNow();
    }
  }

  // 목적: 폐기가 호출한 쪽이 읽어 둔 객체를 분리해 버려, 그 객체의 변경이 저장되지 않는 일이 없는지 확인한다.
  @Test
  @DisplayName("revokeAll 을 부른 트랜잭션에서 먼저 읽은 객체의 변경은 그대로 저장된다")
  void revokeAll_keepsCallerEntities() {
    User user = saveUser("a@devpay.com", "01011110001");
    refreshTokenService.issue(user.getId());
    LocalDateTime now = LocalDateTime.now(clock);
    Long walletId = walletRepository.save(Wallet.create(user.getId(), now)).getId();

    transactionTemplate.executeWithoutResult(
        status -> {
          Wallet loaded = walletRepository.findById(walletId).orElseThrow();
          refreshTokenService.revokeAll(user.getId());
          loaded.withdraw(now);
        });

    assertThat(walletRepository.findById(walletId).orElseThrow().isWithdrawn()).isTrue();
  }

  private enum RevokeRequest {
    REUSE_OF_USED_TOKEN,
    LOGOUT_WITH_USED_TOKEN,
    LOGOUT_WITH_CURRENT_TOKEN,
    REVOKE_ALL
  }

  // 다음 토큰 저장이 끝난 직후에 멈춘다. 저장소는 프록시라 실제 동작은 spy 의 기본 응답에 맡긴다
  @SuppressWarnings("unchecked")
  private void pauseAfterSave(CountDownLatch saved, CountDownLatch finish) {
    Answer<Object> real =
        (Answer<Object>)
            mockingDetails(refreshTokenRepository).getMockCreationSettings().getDefaultAnswer();
    doAnswer(
            invocation -> {
              Object result = real.answer(invocation);
              saved.countDown();
              await(finish);
              return result;
            })
        .when(refreshTokenRepository)
        .save(any(RefreshToken.class));
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private RefreshToken find(String raw) {
    return refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)).orElseThrow();
  }

  private User saveUser(String email, String phone) {
    return userRepository.save(
        User.create("홍길동", email, phone, "hashed-pw", "hashed-pin", UserRole.USER));
  }

  private void assertErrorCode(Runnable action, ErrorCode expected) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
  }
}
