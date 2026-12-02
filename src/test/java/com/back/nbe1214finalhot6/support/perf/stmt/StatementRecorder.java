package com.back.nbe1214finalhot6.support.perf.stmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 문장 계측이 모은 기록의 보관소. 성능 측정(@Tag("perf")) 전용이며 측정 브랜치에서만 쓴다.
 *
 * <p>SQL 문장과 트랜잭션 경계(setAutoCommit(false) = 시작, commit, rollback)를 시각과 함께 쌓는다. 시각은 {@link System#nanoTime()}
 * 이라 한 JVM 안에서만 비교한다. 시나리오 시작 전에 {@link #clear()}, 끝난 뒤에 {@link #snapshot()} 으로 꺼낸다.
 */
public final class StatementRecorder {

  /** 기록 종류. BEGIN 은 setAutoCommit(false)(스프링 트랜잭션 시작), ACQUIRE 는 풀에서 연결을 빌린 시간(getConnection)이다. */
  public enum Kind {
    BEGIN,
    SQL,
    COMMIT,
    ROLLBACK,
    ACQUIRE
  }

  /**
   * 기록 하나.
   *
   * @param connectionId 프록시가 붙인 연결 번호(풀에서 빌릴 때마다 새로 붙는다)
   * @param startNanos 호출 시작, endNanos 호출 끝({@code System.nanoTime()})
   * @param sql SQL 문장(SQL 종류만 있다)
   */
  public record Event(
      long connectionId, String thread, Kind kind, long startNanos, long endNanos, String sql) {

    public long elapsedNanos() {
      return endNanos - startNanos;
    }
  }

  /** 너무 많이 쌓여 메모리가 터지는 것을 막는 상한. 넘으면 버리고 개수를 센다. */
  private static final int MAX_EVENTS = 2_000_000;

  private static final Queue<Event> EVENTS = new ConcurrentLinkedQueue<>();
  private static final AtomicLong SIZE = new AtomicLong();
  private static final AtomicLong DROPPED = new AtomicLong();

  private StatementRecorder() {}

  static void record(Event event) {
    if (SIZE.incrementAndGet() > MAX_EVENTS) {
      SIZE.decrementAndGet();
      DROPPED.incrementAndGet();
      return;
    }
    EVENTS.add(event);
  }

  public static void clear() {
    EVENTS.clear();
    SIZE.set(0);
    DROPPED.set(0);
  }

  public static List<Event> snapshot() {
    return new ArrayList<>(EVENTS);
  }

  /** 상한을 넘어 버린 기록 수. 0이 아니면 결과를 믿지 않는다. */
  public static long dropped() {
    return DROPPED.get();
  }
}
