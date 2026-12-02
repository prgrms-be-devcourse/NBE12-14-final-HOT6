package com.back.nbe1214finalhot6.support.perf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DB 표집기가 정답을 아는 상황에서 맞는 값을 내는지 확인한다. 도구를 믿으려면 먼저 이 확인이 필요하다.
 *
 * <p>① 한 세션이 행을 잠그고 있고 다른 세션이 같은 행을 기다리면 락 대기가 잡히고 막은 쪽이 보인다 ② 락 없이 일하는 활성 세션만 있으면 락 대기 비율은 0이다
 * ③ 서로 반대 순서로 잠그면 교착이 정확히 1번 늘어난다.
 */
@Tag("perf")
@IntegrationTest
@Import(PerfFixture.class)
class DbSamplerTest {

  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired PerfFixture fixture;

  @Test
  @DisplayName("같은 행을 기다리는 세션이 있으면 락 대기 비율이 0보다 크고 막은 쪽 쿼리가 보인다")
  void 락_대기가_잡힌다() throws Exception {
    Long walletId = fixture.wallet(1000);
    CountDownLatch holding = new CountDownLatch(1);

    try (DbSampler sampler = DbSampler.start(dataSource, 20)) {
      CompletableFuture<Void> holder =
          CompletableFuture.runAsync(
              () ->
                  new TransactionTemplate(transactionManager)
                      .executeWithoutResult(
                          s -> {
                            jdbc.queryForList("select id from wallet where id = ? for update", walletId);
                            holding.countDown();
                            sleep(700);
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

      DbSampler.Summary summary = sampler.summary();

      assertThat(summary.lockWaitRatioPct()).isNotNull().isGreaterThan(0.0);
      assertThat(summary.lockWaitSamplePct()).isGreaterThan(0.0);
      assertThat(summary.topBlockers()).isNotEmpty();
      assertThat(summary.deadlocks()).isZero();
    }
  }

  @Test
  @DisplayName("락을 기다리는 세션이 없으면 락 대기 비율은 0이다 (대조군)")
  void 경합이_없으면_0() throws Exception {
    try (DbSampler sampler = DbSampler.start(dataSource, 20)) {
      jdbc.queryForObject("select pg_sleep(0.4) is not null", Boolean.class);

      DbSampler.Summary summary = sampler.summary();

      assertThat(summary.activeSamples()).isGreaterThan(3);
      assertThat(summary.lockWaitRatioPct()).isEqualTo(0.0);
      assertThat(summary.topBlockers()).isEmpty();
    }
  }

  @Test
  @DisplayName("서로 반대 순서로 잠그면 교착이 정확히 1번 늘어난다")
  void 교착_횟수() throws Exception {
    Long a = fixture.wallet(1000);
    Long b = fixture.wallet(1000);
    CountDownLatch bothHold = new CountDownLatch(2);

    try (DbSampler sampler = DbSampler.start(dataSource, 50)) {
      CompletableFuture<Void> one = crossLock(a, b, bothHold);
      CompletableFuture<Void> two = crossLock(b, a, bothHold);
      // 하나는 교착으로 중단된다(40P01). 다른 하나는 이어서 끝난다
      int failed = 0;
      for (CompletableFuture<Void> future : new CompletableFuture[] {one, two}) {
        try {
          future.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
          failed++;
        }
      }

      assertThat(failed).isEqualTo(1);
      assertThat(sampler.summary().deadlocks()).isEqualTo(1);
    }
  }

  @Test
  @DisplayName("Hikari 풀이 아니면 거절한다")
  void 풀이_아니면_거절() {
    DataSource other = new org.springframework.jdbc.datasource.DriverManagerDataSource();
    assertThatThrownBy(() -> DbSampler.start(other, 50)).isInstanceOf(IllegalArgumentException.class);
  }

  private CompletableFuture<Void> crossLock(Long first, Long second, CountDownLatch bothHold) {
    return CompletableFuture.runAsync(
        () ->
            new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                    s -> {
                      jdbc.queryForList("select id from wallet where id = ? for update", first);
                      bothHold.countDown();
                      try {
                        bothHold.await(5, TimeUnit.SECONDS);
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      jdbc.queryForList("select id from wallet where id = ? for update", second);
                    }));
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
