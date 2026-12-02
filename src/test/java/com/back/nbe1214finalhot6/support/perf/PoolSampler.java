package com.back.nbe1214finalhot6.support.perf;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.sql.SQLException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

/**
 * 커넥션 풀 표집기. 일정 간격으로 Hikari 의 대기 스레드 수(threadsAwaitingConnection)와 사용 중인 연결 수를 읽어 최댓값을 남긴다. 성능
 * 측정(@Tag("perf")) 전용이다.
 *
 * <p>풀 대기 수가 0이 아니면 연결을 기다린 요청이 있었다는 뜻이다(풀이 병목). 표집이라 표집 간격보다 짧은 대기는 놓칠 수 있다. 부하를 만들지 않으므로 측정하는
 * 같은 시각에 켜 둔다. {@code DataSource} 가 다른 래퍼(datasource-proxy 등)로 감싸져 있어도 {@code unwrap} 으로 풀을 찾는다.
 *
 * <p>{@code try-with-resources} 로 쓰면 닫을 때 표집이 멈춘다.
 */
public final class PoolSampler implements AutoCloseable {

  /** 표집 결과. {@code pendingMax} 가 풀 대기 최댓값(pool_pending_max)이다. */
  public record Summary(int samples, int pendingMax, int activeMax, int poolSize, long intervalMillis) {}

  private final HikariDataSource pool;
  private final long intervalMillis;
  private final ScheduledExecutorService scheduler;
  private final AtomicInteger samples = new AtomicInteger();
  private final AtomicInteger pendingMax = new AtomicInteger();
  private final AtomicInteger activeMax = new AtomicInteger();

  private PoolSampler(HikariDataSource pool, long intervalMillis) {
    this.pool = pool;
    this.intervalMillis = intervalMillis;
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "pool-sampler");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** 표집을 시작한다. 간격은 100ms 를 권한다. */
  public static PoolSampler start(DataSource dataSource, long intervalMillis) {
    if (intervalMillis < 10) {
      throw new IllegalArgumentException("표집 간격은 10ms 이상이어야 한다: " + intervalMillis);
    }
    PoolSampler sampler = new PoolSampler(findPool(dataSource), intervalMillis);
    sampler.scheduler.scheduleAtFixedRate(sampler::sample, 0, intervalMillis, TimeUnit.MILLISECONDS);
    return sampler;
  }

  private static HikariDataSource findPool(DataSource dataSource) {
    try {
      if (dataSource.isWrapperFor(HikariDataSource.class)) {
        return dataSource.unwrap(HikariDataSource.class);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("Hikari 풀을 찾지 못했다", e);
    }
    throw new IllegalArgumentException("Hikari 풀이 아니다: " + dataSource.getClass().getName());
  }

  private void sample() {
    HikariPoolMXBean bean = pool.getHikariPoolMXBean();
    if (bean == null) {
      return; // 첫 연결 전에는 풀이 아직 없다
    }
    samples.incrementAndGet();
    pendingMax.accumulateAndGet(bean.getThreadsAwaitingConnection(), Math::max);
    activeMax.accumulateAndGet(bean.getActiveConnections(), Math::max);
  }

  /** 지금까지의 결과. 표집을 멈추지는 않는다. */
  public Summary summary() {
    return new Summary(
        samples.get(), pendingMax.get(), activeMax.get(), pool.getMaximumPoolSize(), intervalMillis);
  }

  @Override
  public void close() {
    scheduler.shutdownNow();
  }
}
