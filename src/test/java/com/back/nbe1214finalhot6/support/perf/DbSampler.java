package com.back.nbe1214finalhot6.support.perf;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/**
 * DB 쪽 표집기(Java 판). 일정 간격으로 {@code pg_stat_activity} 를 읽어 락 대기 비율을 재고, 시작·끝의
 * {@code pg_stat_database.deadlocks} 차이로 교착 횟수를 잰다. 성능 측정(@Tag("perf")) 전용이다.
 *
 * <p>{@code loadtest/sampling/db-sampler.js} 와 같은 정의다(k6 쪽 표집은 JS, 하네스 쪽은 이 클래스).
 *
 * <ul>
 *   <li>lock_wait_ratio_pct: 표집한 활성 세션 중 {@code wait_event_type = 'Lock'} 인 세션의 비율(세션 단위)
 *   <li>lock_wait_sample_pct: 활성 세션이 있던 표집 중 락 대기가 하나라도 있던 표집의 비율
 *   <li>deadlocks: 시작과 끝의 차이
 * </ul>
 *
 * <p><b>앱의 커넥션 풀을 쓰지 않는다.</b> 표집이 풀 연결을 하나 점유하면 풀 대기 수(pool_pending_max)가 바뀌기 때문이다. 풀의 접속 정보로 별도 연결을
 * 하나 연다. 표집이라 표집 간격보다 짧은 대기는 놓칠 수 있다.
 */
public final class DbSampler implements AutoCloseable {

  /** 표집 결과. 활성 세션이 한 번도 없었으면 비율은 null 이다. */
  public record Summary(
      int samples,
      int activeSamples,
      Double lockWaitRatioPct,
      Double lockWaitSamplePct,
      int idleInTransactionMax,
      long deadlocks,
      List<Blocker> topBlockers,
      long intervalMillis) {}

  /** 막은 쪽 쿼리와 기다린 쪽 쿼리 쌍의 빈도. */
  public record Blocker(String pair, int count) {}

  private static final String SAMPLE_SQL =
      """
      select
        count(*) filter (where state = 'active'),
        count(*) filter (where state = 'active' and wait_event_type = 'Lock'),
        count(*) filter (where state = 'idle in transaction')
      from pg_stat_activity
      where datname = current_database() and backend_type = 'client backend' and pid <> pg_backend_pid()
      """;

  private static final String WAITERS_SQL =
      """
      select left(regexp_replace(w.query, '\\s+', ' ', 'g'), 100),
             (select left(regexp_replace(b.query, '\\s+', ' ', 'g'), 100)
                from pg_stat_activity b where b.pid = (pg_blocking_pids(w.pid))[1])
      from pg_stat_activity w
      where w.datname = current_database() and w.wait_event_type = 'Lock' and w.pid <> pg_backend_pid()
      """;

  private static final String DEADLOCK_SQL =
      "select deadlocks from pg_stat_database where datname = current_database()";

  private final Connection connection;
  private final long intervalMillis;
  private final long deadlocksBefore;
  private final ScheduledExecutorService scheduler;
  private final Object lock = new Object();
  private final Map<String, Integer> pairs = new HashMap<>();
  private int samples;
  private int activeSamples;
  private long activeTotal;
  private long waitTotal;
  private int waitSamples;
  private int idleMax;
  private volatile boolean closed;

  private DbSampler(Connection connection, long intervalMillis) throws SQLException {
    this.connection = connection;
    this.intervalMillis = intervalMillis;
    this.deadlocksBefore = deadlocks(connection);
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "db-sampler");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** 표집을 시작한다. 간격은 10ms 이상이어야 하며 20~50ms 를 권한다(한 번의 부하가 수십~수백 ms 로 짧아서). */
  public static DbSampler start(DataSource dataSource, long intervalMillis) {
    if (intervalMillis < 10) {
      throw new IllegalArgumentException("표집 간격은 10ms 이상이어야 한다: " + intervalMillis);
    }
    try {
      HikariDataSource pool = unwrap(dataSource);
      Connection connection =
          DriverManager.getConnection(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
      connection.setAutoCommit(true);
      DbSampler sampler = new DbSampler(connection, intervalMillis);
      sampler.scheduler.scheduleAtFixedRate(sampler::sample, 0, intervalMillis, TimeUnit.MILLISECONDS);
      return sampler;
    } catch (SQLException e) {
      throw new IllegalStateException("DB 표집 연결을 열지 못했다", e);
    }
  }

  private static HikariDataSource unwrap(DataSource dataSource) throws SQLException {
    if (dataSource.isWrapperFor(HikariDataSource.class)) {
      return dataSource.unwrap(HikariDataSource.class);
    }
    throw new IllegalArgumentException("Hikari 풀이 아니다: " + dataSource.getClass().getName());
  }

  private static long deadlocks(Connection connection) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(DEADLOCK_SQL);
        ResultSet rs = statement.executeQuery()) {
      return rs.next() ? rs.getLong(1) : 0L;
    }
  }

  private void sample() {
    if (closed) {
      return;
    }
    try {
      int active;
      int waiting;
      int idleInTx;
      try (PreparedStatement statement = connection.prepareStatement(SAMPLE_SQL);
          ResultSet rs = statement.executeQuery()) {
        rs.next();
        active = rs.getInt(1);
        waiting = rs.getInt(2);
        idleInTx = rs.getInt(3);
      }
      List<String> waiters = new ArrayList<>();
      if (waiting > 0) {
        try (PreparedStatement statement = connection.prepareStatement(WAITERS_SQL);
            ResultSet rs = statement.executeQuery()) {
          while (rs.next()) {
            String blocker = rs.getString(2);
            waiters.add((blocker == null ? "(알 수 없음)" : blocker) + " <- " + rs.getString(1));
          }
        }
      }
      synchronized (lock) {
        samples++;
        idleMax = Math.max(idleMax, idleInTx);
        if (active > 0) {
          activeSamples++;
          activeTotal += active;
          waitTotal += waiting;
          if (waiting > 0) {
            waitSamples++;
          }
        }
        waiters.forEach(pair -> pairs.merge(pair, 1, Integer::sum));
      }
    } catch (SQLException e) {
      // 한 번 못 읽어도 표집은 계속한다. 닫는 중의 오류는 무시한다
    }
  }

  /** 지금까지의 결과. 교착 횟수는 이 시각에 읽는다. 표집을 멈추지는 않는다. */
  public Summary summary() {
    long deadlockDelta;
    synchronized (lock) {
      // 표집 연결은 한 스레드(표집기)만 쓰는 게 안전해서, 요약 시에는 표집기를 잠시 멈춘다
      try {
        deadlockDelta = deadlocks(connection) - deadlocksBefore;
      } catch (SQLException e) {
        deadlockDelta = -1;
      }
      List<Blocker> top =
          pairs.entrySet().stream()
              .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder()))
              .limit(3)
              .map(e -> new Blocker(e.getKey(), e.getValue()))
              .toList();
      return new Summary(
          samples,
          activeSamples,
          pct(waitTotal, activeTotal),
          pct(waitSamples, activeSamples),
          idleMax,
          deadlockDelta,
          top,
          intervalMillis);
    }
  }

  private static Double pct(long part, long whole) {
    return whole == 0 ? null : Math.round(part * 10_000.0 / whole) / 100.0;
  }

  @Override
  public void close() {
    closed = true;
    scheduler.shutdownNow();
    try {
      scheduler.awaitTermination(2, TimeUnit.SECONDS);
      connection.close();
    } catch (SQLException | InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
