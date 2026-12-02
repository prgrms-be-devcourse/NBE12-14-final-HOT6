package com.back.nbe1214finalhot6.support.perf.stmt;

import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Event;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 문장 기록을 트랜잭션으로 묶어 구간별 시간, 잠금 보유 시간, 락 순서, 요청당 쿼리 수를 계산한다.
 *
 * <p>정의(팀 공유 문서와 같다)
 *
 * <ul>
 *   <li>트랜잭션: 한 연결에서 {@code setAutoCommit(false)}(BEGIN)부터 commit·rollback 까지. 트랜잭션 밖(자동 커밋)의 문장은 한 문장이
 *       한 트랜잭션이다
 *   <li>구간: 문장이 건드리는 <b>테이블</b>로 나눈다(JPA 는 SQL 을 flush·커밋 시점에 보내므로 메서드로 나누지 않는다). 구간 시간은 그
 *       테이블 문장의 소요 시간 합이며 락 대기를 포함한다
 *   <li>락 문장: {@code SELECT … FOR UPDATE|FOR NO KEY UPDATE|FOR SHARE|FOR KEY SHARE}, {@code UPDATE}, {@code DELETE}
 *       (조건부 UPDATE 도 행을 잠근다)
 *   <li>잠금 보유 시간: 테이블마다 <b>처음 잠근 문장이 끝난 시각 ~ 커밋 끝</b>
 *   <li>락 순서: 락 문장의 테이블을 처음 나온 순서대로 나열한 것. 같은 락 순서를 가진 트랜잭션을 한 묶음(경로)으로 본다
 * </ul>
 *
 * <p>한계: 첫 번째 테이블만 읽으므로 조인으로 여러 테이블을 잠그는 문장은 첫 테이블로만 센다. 문장이 잠그는 <b>행 수</b>는 알 수 없다.
 */
public final class TxAnalyzer {

  private static final Pattern TABLE =
      Pattern.compile(
          "\\b(?:from|update|into|join)\\s+(?:only\\s+)?\"?([a-z_][a-z0-9_.]*)\"?",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern ROW_LOCK =
      Pattern.compile("\\bfor\\s+(?:no\\s+key\\s+update|update|key\\s+share|share)\\b", Pattern.CASE_INSENSITIVE);
  private static final String NO_TABLE = "(none)";
  private static final String READ_ONLY = "(락 없음)";

  private TxAnalyzer() {}

  /** 문장 하나. */
  public record Stmt(String table, boolean lock, long startNanos, long endNanos, String sql) {

    public long elapsedNanos() {
      return endNanos - startNanos;
    }
  }

  /**
   * 트랜잭션 하나.
   *
   * @param finished commit·rollback 으로 끝났거나 자동 커밋 문장이면 true. 끝나지 않은 것은 분석에서 뺀다
   */
  public record Tx(
      long connectionId,
      String thread,
      long startNanos,
      long endNanos,
      long commitNanos,
      boolean rolledBack,
      boolean finished,
      List<Stmt> stmts) {

    public long totalNanos() {
      return endNanos - startNanos;
    }

    /** 락 문장의 테이블을 처음 나온 순서대로. */
    public List<String> lockOrder() {
      Set<String> order = new LinkedHashSet<>();
      for (Stmt stmt : stmts) {
        if (stmt.lock()) {
          order.add(stmt.table());
        }
      }
      return List.copyOf(order);
    }

    /** 테이블별 잠금 보유 시간(ns): 그 테이블을 처음 잠근 문장이 끝난 시각 ~ 트랜잭션 끝. */
    public Map<String, Long> lockHoldNanos() {
      Map<String, Long> hold = new LinkedHashMap<>();
      for (Stmt stmt : stmts) {
        if (stmt.lock()) {
          hold.putIfAbsent(stmt.table(), endNanos - stmt.endNanos());
        }
      }
      return hold;
    }
  }

  // ---------- 기록 → 트랜잭션 ----------

  public static List<Tx> transactions(List<Event> events) {
    Map<Long, List<Event>> byConnection = new TreeMap<>();
    for (Event event : events) {
      if (event.kind() == Kind.ACQUIRE) {
        continue; // 연결 번호가 없는 기록은 트랜잭션에 넣지 않는다(풀 대기 요약에서 따로 쓴다)
      }
      byConnection.computeIfAbsent(event.connectionId(), k -> new ArrayList<>()).add(event);
    }
    List<Tx> result = new ArrayList<>();
    for (List<Event> list : byConnection.values()) {
      list.sort(Comparator.comparingLong(Event::startNanos));
      result.addAll(split(list));
    }
    return result;
  }

  private static List<Tx> split(List<Event> events) {
    List<Tx> result = new ArrayList<>();
    List<Stmt> stmts = new ArrayList<>();
    long beginStart = -1;
    boolean inTx = false;
    for (Event event : events) {
      switch (event.kind()) {
        case BEGIN -> {
          if (inTx) {
            result.add(unfinished(event, stmts, beginStart));
          }
          inTx = true;
          beginStart = event.startNanos();
          stmts = new ArrayList<>();
        }
        case SQL -> {
          Stmt stmt = stmt(event);
          if (inTx) {
            stmts.add(stmt);
          } else {
            result.add(
                new Tx(
                    event.connectionId(), event.thread(), event.startNanos(), event.endNanos(), 0,
                    false, true, List.of(stmt)));
          }
        }
        case COMMIT, ROLLBACK -> {
          if (inTx) {
            long start = stmts.isEmpty() ? beginStart : Math.min(beginStart, stmts.get(0).startNanos());
            result.add(
                new Tx(
                    event.connectionId(), event.thread(), start, event.endNanos(), event.elapsedNanos(),
                    event.kind() == Kind.ROLLBACK, true, stmts));
            inTx = false;
            stmts = new ArrayList<>();
          }
        }
      }
    }
    if (inTx && !stmts.isEmpty()) {
      Event last = events.get(events.size() - 1);
      result.add(unfinished(last, stmts, beginStart));
    }
    return result;
  }

  private static Tx unfinished(Event at, List<Stmt> stmts, long beginStart) {
    long end = stmts.isEmpty() ? at.endNanos() : stmts.get(stmts.size() - 1).endNanos();
    return new Tx(at.connectionId(), at.thread(), beginStart, end, 0, false, false, stmts);
  }

  static Stmt stmt(Event event) {
    String sql = event.sql() == null ? "" : event.sql();
    String lower = sql.trim().toLowerCase(Locale.ROOT);
    boolean lock =
        lower.startsWith("update ") || lower.startsWith("delete ") || ROW_LOCK.matcher(lower).find();
    Matcher matcher = TABLE.matcher(sql);
    String table = matcher.find() ? matcher.group(1).toLowerCase(Locale.ROOT) : NO_TABLE;
    int dot = table.lastIndexOf('.');
    if (dot >= 0) {
      table = table.substring(dot + 1);
    }
    return new Stmt(table, lock, event.startNanos(), event.endNanos(), sql);
  }

  // ---------- 트랜잭션 → 요약 ----------

  /** 같은 락 순서(경로)별로 묶어 요약한다. 숫자는 중앙값(p50)과 최댓값, 개수(n)다. */
  public static Map<String, Object> summarize(List<Tx> transactions) {
    Map<String, List<Tx>> groups = new LinkedHashMap<>();
    int unfinished = 0;
    for (Tx tx : transactions) {
      if (!tx.finished()) {
        unfinished++;
        continue;
      }
      List<String> order = tx.lockOrder();
      String key = order.isEmpty() ? READ_ONLY : String.join(" > ", order);
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(tx);
    }
    Map<String, Object> paths = new LinkedHashMap<>();
    groups.entrySet().stream()
        .sorted((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()))
        .forEach(entry -> paths.put(entry.getKey(), summarizeGroup(entry.getValue())));

    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("transactions", transactions.size() - unfinished);
    summary.put("unfinished", unfinished);
    summary.put("paths", paths);
    return summary;
  }

  private static Map<String, Object> summarizeGroup(List<Tx> txs) {
    List<Long> total = new ArrayList<>();
    List<Long> stmtCount = new ArrayList<>();
    List<Long> commit = new ArrayList<>();
    List<Long> other = new ArrayList<>();
    Map<String, List<Long>> hold = new LinkedHashMap<>();
    Map<String, List<Long>> segment = new LinkedHashMap<>();
    int rollbacks = 0;
    for (Tx tx : txs) {
      total.add(tx.totalNanos());
      stmtCount.add((long) tx.stmts().size());
      commit.add(tx.commitNanos());
      if (tx.rolledBack()) {
        rollbacks++;
      }
      long statementNanos = 0;
      Map<String, Long> perTable = new LinkedHashMap<>();
      for (Stmt stmt : tx.stmts()) {
        statementNanos += stmt.elapsedNanos();
        perTable.merge(stmt.table(), stmt.elapsedNanos(), Long::sum);
      }
      perTable.forEach((table, nanos) -> segment.computeIfAbsent(table, k -> new ArrayList<>()).add(nanos));
      other.add(Math.max(0, tx.totalNanos() - statementNanos - tx.commitNanos()));
      tx.lockHoldNanos().forEach((table, nanos) -> hold.computeIfAbsent(table, k -> new ArrayList<>()).add(nanos));
    }
    Map<String, Object> group = new LinkedHashMap<>();
    group.put("count", txs.size());
    group.put("rollbacks", rollbacks);
    group.put("tx_ms", stat(total, 1_000_000.0));
    group.put("stmt_per_req", stat(stmtCount, 1.0));
    group.put("lock_hold_ms", statMap(hold));
    Map<String, Object> segments = new LinkedHashMap<>(statMap(segment));
    segments.put("(commit)", stat(commit, 1_000_000.0));
    segments.put("(문장 사이 앱 시간)", stat(other, 1_000_000.0));
    group.put("segment_ms", segments);
    return group;
  }

  private static Map<String, Object> statMap(Map<String, List<Long>> values) {
    Map<String, Object> result = new LinkedHashMap<>();
    values.forEach((key, list) -> result.put(key, stat(list, 1_000_000.0)));
    return result;
  }

  /** 풀에서 연결을 빌리는 데 걸린 시간(ms) 요약. 기록이 없으면 null. 풀 대기 시간 + 새 연결을 만드는 시간이다. */
  static Map<String, Object> acquireSummary(List<Event> events) {
    List<Long> nanos = events.stream().filter(e -> e.kind() == Kind.ACQUIRE).map(Event::elapsedNanos).toList();
    return nanos.isEmpty() ? null : stat(nanos, 1_000_000.0);
  }

  /** 중앙값(nearest-rank)·최댓값·표본 수. 표본이 적으면 최댓값과 가깝다. */
  static Map<String, Object> stat(List<Long> values, double divisor) {
    List<Long> sorted = new ArrayList<>(values);
    sorted.sort(Long::compare);
    int n = sorted.size();
    Map<String, Object> stat = new LinkedHashMap<>();
    stat.put("p50", round(sorted.get(Math.max(0, (int) Math.ceil(n * 0.5) - 1)) / divisor));
    stat.put("max", round(sorted.get(n - 1) / divisor));
    stat.put("n", n);
    return stat;
  }

  private static double round(double value) {
    return Math.round(value * 1000.0) / 1000.0;
  }
}
