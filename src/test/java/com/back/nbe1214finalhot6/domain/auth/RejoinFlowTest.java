package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.PersonalDataCipher;
import com.back.nbe1214finalhot6.domain.auth.service.RejoinHashPurgeScheduler;
import com.back.nbe1214finalhot6.domain.auth.service.RejoinRestriction;
import com.back.nbe1214finalhot6.domain.auth.service.WithdrawnArchivePurgeScheduler;
import com.back.nbe1214finalhot6.domain.auth.service.WithdrawnArchiveRetention;
import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 탈퇴하면 개인정보가 비고 따로 암호화해 보관되는지, 1개월 동안 같은 이메일·전화번호의 가입이 막히는지를 실제 서비스와 DB 로 확인한다.
 *
 * <p>탈퇴와 가입은 커밋돼야 서로 보이므로 테스트를 트랜잭션으로 감싸지 않고, 끝나면 만든 행을 지운다.
 */
@IntegrationTest
class RejoinFlowTest {

  private static final String EMAIL = "rejoin@devpay.com";
  private static final String PHONE = "01066660001";
  private static final String OTHER_EMAIL = "other@devpay.com";
  private static final String OTHER_PHONE = "01066660002";
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  @Autowired AuthService authService;
  @Autowired WithdrawalService withdrawalService;
  @Autowired RejoinRestriction rejoinRestriction;
  @Autowired WithdrawnArchiveRetention archiveRetention;
  @Autowired WithdrawnArchivePurgeScheduler archivePurgeScheduler;
  @Autowired RejoinHashPurgeScheduler hashPurgeScheduler;
  @Autowired ScheduledTaskHolder scheduledTasks;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;
  @MockitoSpyBean PersonalDataCipher cipher;

  @AfterEach
  void cleanUp() {
    for (String table :
        new String[] {
          "wallet_transaction",
          "refund",
          "account_transaction",
          "wallet",
          "account",
          "withdrawn_user_archive",
          "users"
        }) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  @Test
  @DisplayName("탈퇴하면 회원 정보의 개인정보는 비고, 보관 테이블에는 암호문만 남는다")
  void anonymizeAndArchive() {
    Long userId = signup(EMAIL, PHONE);
    withdraw(userId);

    Map<String, Object> user =
        jdbcTemplate.queryForMap("select * from users where id = ?", userId);
    assertThat(user.get("name")).isEqualTo("탈퇴회원" + userId);
    assertThat(user.get("email")).isEqualTo("");
    assertThat(user.get("phone")).isEqualTo("");
    assertThat(user.get("password_hash")).isEqualTo("");
    assertThat(user.get("pin_hash")).isEqualTo("");
    assertThat(user.get("status")).isEqualTo("WITHDRAWN");
    assertThat(user.get("email_hash")).isEqualTo(cipher.hash(EMAIL));
    assertThat(user.get("phone_hash")).isEqualTo(cipher.hash(PHONE));

    Map<String, Object> archive =
        jdbcTemplate.queryForMap("select * from withdrawn_user_archive where user_id = ?", userId);
    String name = (String) archive.get("encrypted_name");
    String email = (String) archive.get("encrypted_email");
    String phone = (String) archive.get("encrypted_phone");
    assertThat(name + email + phone).doesNotContain("홍길동", EMAIL, PHONE);
    assertThat(cipher.decrypt(name)).isEqualTo("홍길동");
    assertThat(cipher.decrypt(email)).isEqualTo(EMAIL);
    assertThat(cipher.decrypt(phone)).isEqualTo(PHONE);
    LocalDateTime withdrawnAt = time(archive.get("withdrawn_at"));
    assertThat(time(archive.get("expires_at"))).isEqualTo(withdrawnAt.plusYears(5));
  }

  @Test
  @DisplayName("보관에 실패하면 환불까지 모두 취소되어 탈퇴되지 않는다")
  void rollbackWhenArchiveFails() {
    Long userId = signup(EMAIL, PHONE);
    jdbcTemplate.update("update wallet set balance = 50000");
    long accountBefore = jdbcTemplate.queryForObject("select balance from account", Long.class);
    doThrow(new IllegalStateException("암호화 실패")).when(cipher).encrypt(anyString());

    assertThatThrownBy(() -> withdraw(userId)).isInstanceOf(IllegalStateException.class);

    assertThat(jdbcTemplate.queryForObject("select status from users", String.class))
        .isEqualTo("ACTIVE");
    assertThat(jdbcTemplate.queryForObject("select email from users", String.class))
        .isEqualTo(EMAIL);
    assertThat(jdbcTemplate.queryForObject("select balance from wallet", Long.class))
        .isEqualTo(50_000L);
    assertThat(jdbcTemplate.queryForObject("select balance from account", Long.class))
        .isEqualTo(accountBefore);
    assertThat(count("refund")).isZero();
    assertThat(count("withdrawn_user_archive")).isZero();
  }

  @Test
  @DisplayName("1개월 동안은 이메일이나 전화번호 하나만 같아도 AUTH-009 이고, 다른 종류의 계정은 가입할 수 있다")
  void blockedForOneMonth() {
    Long userId = signup(EMAIL, PHONE);
    withdraw(userId);

    clock.set(withdrawnAt(userId).plusMonths(1).minusSeconds(1).atZone(KST).toInstant());
    assertError(() -> signup(EMAIL, OTHER_PHONE), AuthErrorCode.REJOIN_TOO_EARLY);
    assertError(() -> signup(OTHER_EMAIL, PHONE), AuthErrorCode.REJOIN_TOO_EARLY);
    assertThat(authService.signupOwner(request(EMAIL, PHONE)).id()).isNotEqualTo(userId);
  }

  @Test
  @DisplayName("1개월이 지나면 처음 가입처럼 새 계좌와 지갑을 받고, 이전 계정의 기록은 그대로다")
  void rejoinAfterOneMonth() {
    Long oldId = signup(EMAIL, PHONE);
    withdraw(oldId);
    Map<String, Object> oldAccount =
        jdbcTemplate.queryForMap("select * from account where user_id = ?", oldId);

    clock.set(withdrawnAt(oldId).plusMonths(1).atZone(KST).toInstant());
    Long newId = signup(EMAIL, PHONE);

    assertThat(newId).isNotEqualTo(oldId);
    assertThat(
            jdbcTemplate.queryForObject(
                "select balance from account where user_id = ?", Long.class, newId))
        .isEqualTo(5_000_000L);
    assertThat(
            jdbcTemplate.queryForObject(
                "select status from wallet where user_id = ?", String.class, newId))
        .isEqualTo("ACTIVE");
    assertThat(jdbcTemplate.queryForMap("select * from account where user_id = ?", oldId))
        .isEqualTo(oldAccount);
  }

  // 목적: 월말 탈퇴에서 "달력으로 한 달"이 가입 확인과 삭제에서 똑같이 계산되는지 확인한다(1월 31일 → 2월 28일).
  @Test
  @DisplayName("한 달이 지난 비교값만 지우고, 지우는 시점과 가입이 풀리는 시점이 같다")
  void purgeExpiredHashes() {
    clock.set(LocalDateTime.of(2027, 1, 31, 10, 0).atZone(KST).toInstant());
    Long userId = signup(EMAIL, PHONE);
    withdraw(userId);

    clock.set(LocalDateTime.of(2027, 2, 28, 9, 59).atZone(KST).toInstant());
    assertThat(rejoinRestriction.purgeExpiredHashes()).isZero();
    assertError(() -> signup(EMAIL, PHONE), AuthErrorCode.REJOIN_TOO_EARLY);

    clock.set(LocalDateTime.of(2027, 2, 28, 10, 0).atZone(KST).toInstant());
    assertThat(rejoinRestriction.purgeExpiredHashes()).isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from users where email_hash is not null or phone_hash is not null",
                Integer.class))
        .isZero();
    assertThat(signup(EMAIL, PHONE)).isNotEqualTo(userId);
    assertThat(count("withdrawn_user_archive")).isEqualTo(1);
  }

  @Test
  @DisplayName("비교값 정리 스케줄러는 한 달이 지난 값만 지운다")
  void hashPurgeScheduler() {
    clock.set(LocalDateTime.of(2027, 3, 1, 10, 0).atZone(KST).toInstant());
    withdraw(signup(EMAIL, PHONE));
    String remaining = "select count(*) from users where email_hash is not null";

    hashPurgeScheduler.purge();
    assertThat(jdbcTemplate.queryForObject(remaining, Integer.class)).isOne();

    clock.set(LocalDateTime.of(2027, 4, 1, 10, 0).atZone(KST).toInstant());
    hashPurgeScheduler.purge();
    assertThat(jdbcTemplate.queryForObject(remaining, Integer.class)).isZero();
  }

  // 목적: 5년이 되기 전에는 남기고, 5년이 된 것만 지우며, 회원 행과 돈의 기록은 건드리지 않는지 확인한다.
  @Test
  @DisplayName("보관한 지 5년이 지난 정보만 지우고, 회원 행과 계좌·지갑 기록은 남는다")
  void purgeExpiredArchives() {
    clock.set(LocalDateTime.of(2027, 1, 31, 10, 0).atZone(KST).toInstant());
    Long oldUser = signup(EMAIL, PHONE);
    withdraw(oldUser);
    clock.set(LocalDateTime.of(2027, 3, 2, 10, 0).atZone(KST).toInstant());
    Long recentUser = signup(OTHER_EMAIL, OTHER_PHONE);
    withdraw(recentUser);
    int users = count("users");
    int accounts = count("account");
    int accountTransactions = count("account_transaction");
    int wallets = count("wallet");

    clock.set(withdrawnAt(oldUser).plusYears(5).minusSeconds(1).atZone(KST).toInstant());
    assertThat(archiveRetention.purgeExpired()).isZero();
    assertThat(count("withdrawn_user_archive")).isEqualTo(2);

    clock.set(withdrawnAt(oldUser).plusYears(5).atZone(KST).toInstant());
    assertThat(archiveRetention.purgeExpired()).isEqualTo(1);
    assertThat(archivedUserIds()).containsExactly(recentUser);
    assertThat(archiveRetention.purgeExpired()).isZero();
    assertThat(count("users")).isEqualTo(users);
    assertThat(count("account")).isEqualTo(accounts);
    assertThat(count("account_transaction")).isEqualTo(accountTransactions);
    assertThat(count("wallet")).isEqualTo(wallets);

    // 지울 것이 없을 때의 실행
    archivePurgeScheduler.purge();
    assertThat(archivedUserIds()).containsExactly(recentUser);

    // 서버가 꺼져 있어 기한이 지난 뒤에 돌아도 지운다
    clock.set(withdrawnAt(recentUser).plusYears(5).plusDays(3).atZone(KST).toInstant());
    archivePurgeScheduler.purge();
    assertThat(archivedUserIds()).isEmpty();
  }

  @Test
  @DisplayName("보관 정보 삭제는 매일 한국 시간 낮 12시로 등록된다")
  void archivePurgeScheduledAtNoon() {
    Instant morning = LocalDateTime.of(2027, 1, 1, 9, 0).atZone(KST).toInstant();

    assertThat(scheduledTasks.getScheduledTasks())
        .map(ScheduledTask::getTask)
        .filteredOn(task -> task.toString().endsWith("WithdrawnArchivePurgeScheduler.purge"))
        .singleElement()
        .isInstanceOfSatisfying(
            CronTask.class,
            task ->
                assertThat(
                        task.getTrigger()
                            .nextExecution(new SimpleTriggerContext(Clock.fixed(morning, KST))))
                    .isEqualTo(LocalDateTime.of(2027, 1, 1, 12, 0).atZone(KST).toInstant()));
  }

  private List<Long> archivedUserIds() {
    return jdbcTemplate.queryForList(
        "select user_id from withdrawn_user_archive order by user_id", Long.class);
  }

  // 목적: 탈퇴가 끝나는 순간에 같은 값으로 가입해도, 중복 확인이나 재가입 제한 중 하나에는 반드시 걸리는지 확인한다.
  @Test
  @DisplayName("탈퇴와 같은 값의 가입이 동시에 와도 가입되지 않는다")
  void withdrawAndSignupAtOnce() throws Exception {
    for (int round = 0; round < 5; round++) {
      String email = "race" + round + "@devpay.com";
      String phone = "0106666100" + round;
      Long userId = signup(email, phone);
      CountDownLatch start = new CountDownLatch(1);

      CompletableFuture<Void> withdrawal =
          CompletableFuture.runAsync(
              () -> {
                await(start);
                withdraw(userId);
              });
      CompletableFuture<Throwable> signup =
          CompletableFuture.supplyAsync(
              () -> {
                await(start);
                try {
                  signup(email, phone);
                  return null;
                } catch (BusinessException e) {
                  return e;
                }
              });
      start.countDown();

      withdrawal.get(10, TimeUnit.SECONDS);
      assertThat(signup.get(10, TimeUnit.SECONDS))
          .isInstanceOfSatisfying(
              BusinessException.class,
              e ->
                  assertThat(e.getErrorCode())
                      .isIn(AuthErrorCode.DUPLICATE_EMAIL, AuthErrorCode.REJOIN_TOO_EARLY));
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private SignupRequest request(String email, String phone) {
    return new SignupRequest("홍길동", email, "Password1!", phone, "123456");
  }

  private Long signup(String email, String phone) {
    return authService.signup(request(email, phone)).id();
  }

  private void withdraw(Long userId) {
    Long walletId =
        jdbcTemplate.queryForObject("select id from wallet where user_id = ?", Long.class, userId);
    long balance =
        jdbcTemplate.queryForObject(
            "select balance from wallet where id = ?", Long.class, walletId);
    withdrawalService.settle(userId, walletId, balance, UUID.randomUUID().toString());
  }

  private LocalDateTime withdrawnAt(Long userId) {
    return time(
        jdbcTemplate.queryForMap("select withdrawn_at from users where id = ?", userId)
            .get("withdrawn_at"));
  }

  private static LocalDateTime time(Object column) {
    return ((java.sql.Timestamp) column).toLocalDateTime();
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class);
  }

  private void assertError(Runnable action, ErrorCode expected) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
  }
}
