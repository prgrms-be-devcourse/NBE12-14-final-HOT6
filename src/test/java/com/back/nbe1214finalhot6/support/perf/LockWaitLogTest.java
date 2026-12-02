package com.back.nbe1214finalhot6.support.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 락 대기 로그 요약이 정답을 아는 상황에서 맞는 값을 내는지 확인한다. 도구를 믿으려면 먼저 이 확인이 필요하다.
 *
 * <p>한 세션이 행을 0.4초 쥐고 다른 세션이 기다리면 기다린 시간이 0.3~0.5초로 나와야 하고, 경합이 없으면 0건이어야 한다.
 */
@Tag("perf")
@IntegrationTest
@Import(PerfFixture.class)
@TestPropertySource(
    properties =
        "spring.datasource.hikari.connection-init-sql=set log_lock_waits = on; set deadlock_timeout = '5ms'")
class LockWaitLogTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired PerfFixture fixture;

  @Test
  @DisplayName("행을 0.4초 쥐고 있으면, 기다린 세션의 대기 시간이 0.3~0.5초로 로그에서 읽힌다")
  void 대기_시간이_읽힌다() throws Exception {
    Long walletId = fixture.wallet(1000);
    CountDownLatch holding = new CountDownLatch(1);
    LockWaitLog log = LockWaitLog.start();

    CompletableFuture<Void> holder =
        CompletableFuture.runAsync(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        s -> {
                          jdbc.queryForList("select id from wallet where id = ? for update", walletId);
                          holding.countDown();
                          sleep(400);
                        }));
    assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<Void> waiter =
        CompletableFuture.runAsync(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        s -> jdbc.queryForList("select id from wallet where id = ? for update", walletId)));
    holder.get(10, TimeUnit.SECONDS);
    waiter.get(10, TimeUnit.SECONDS);
    sleep(300); // 서버가 로그를 쓰는 시간

    LockWaitLog.Summary summary = log.summary();

    assertThat(summary.available()).isTrue();
    assertThat(summary.waits()).isGreaterThanOrEqualTo(1);
    assertThat(summary.maxMs()).isBetween(300.0, 500.0);
  }

  @Test
  @DisplayName("경합이 없으면 대기 기록이 없다 (대조군)")
  void 경합이_없으면_없다() {
    Long walletId = fixture.wallet(1000);
    LockWaitLog log = LockWaitLog.start();

    new TransactionTemplate(transactionManager)
        .executeWithoutResult(s -> jdbc.queryForList("select id from wallet where id = ? for update", walletId));
    sleep(300);

    assertThat(log.summary().waits()).isZero();
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
