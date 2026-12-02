package com.back.nbe1214finalhot6.support.perf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 풀 표집기가 정답을 아는 상황에서 맞는 값을 내는지 확인한다. 도구를 믿으려면 먼저 이 확인이 필요하다.
 *
 * <p>테스트 프로필의 풀 크기는 2다. 연결을 오래 쥔 스레드 6개가 동시에 요청하면 2개는 연결을 받고 4개는 기다린다.
 */
@Tag("perf")
@IntegrationTest
class PoolSamplerTest {

  private static final int HOLD_MILLIS = 600;

  @Autowired DataSource dataSource;

  @Test
  @DisplayName("연결보다 많은 스레드가 몰리면 대기 스레드 수가 잡힌다")
  void 경합이_있으면_대기가_잡힌다() throws Exception {
    PoolSampler.Summary summary = holdConnections(6);

    assertThat(summary.poolSize()).isEqualTo(2);
    assertThat(summary.activeMax()).isEqualTo(2);
    assertThat(summary.pendingMax()).isGreaterThanOrEqualTo(3); // 이론값 4. 시작 순서에 따라 하나쯤 덜 잡힐 수 있다
    assertThat(summary.samples()).isGreaterThan(3);
  }

  @Test
  @DisplayName("경합이 없으면 대기는 0이다 (대조군)")
  void 경합이_없으면_대기가_없다() throws Exception {
    PoolSampler.Summary summary = holdConnections(1);

    assertThat(summary.pendingMax()).isZero();
    assertThat(summary.activeMax()).isEqualTo(1);
  }

  @Test
  @DisplayName("Hikari 풀이 아니면 거절한다")
  void 풀이_아니면_거절() {
    DataSource other = new org.springframework.jdbc.datasource.DriverManagerDataSource();
    assertThatThrownBy(() -> PoolSampler.start(other, 100)).isInstanceOf(IllegalArgumentException.class);
  }

  private PoolSampler.Summary holdConnections(int threads) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    CountDownLatch go = new CountDownLatch(1);
    try (PoolSampler sampler = PoolSampler.start(dataSource, 50)) {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        futures.add(
            executor.submit(
                () -> {
                  go.await();
                  try (Connection connection = dataSource.getConnection()) {
                    Thread.sleep(HOLD_MILLIS);
                  }
                  return null;
                }));
      }
      go.countDown();
      for (Future<?> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }
      return sampler.summary();
    } finally {
      executor.shutdownNow();
    }
  }
}
