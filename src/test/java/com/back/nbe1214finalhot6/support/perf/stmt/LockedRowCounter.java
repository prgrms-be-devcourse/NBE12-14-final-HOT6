package com.back.nbe1214finalhot6.support.perf.stmt;

import com.back.nbe1214finalhot6.support.perf.stmt.TxAnalyzer.Stmt;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

/**
 * 트랜잭션이 <b>커밋 직전에 잡고 있는 행 수</b>를 센다(진단 실행 전용, 기본 꺼짐).
 *
 * <p>락 문장(FOR UPDATE·UPDATE·DELETE)이 건드린 테이블마다, 커밋하기 직전에 같은 연결에서 {@code pageinspect} 로 "이 트랜잭션이 xmax 를 쥔 기존 행"을
 * 센다. 이 트랜잭션이 새로 만든 버전(INSERT·UPDATE 결과)은 세지 않아 행당 1로 센다. {@code pgrowlocks} 는 UPDATE 한 행을 보여 주지 않아서 쓰지
 * 않는다. 테이블 전체를 읽으므로 작은 측정 DB 에서 적은 요청으로만 쓴다.
 *
 * <p>{@code create extension pageinspect} 가 미리 되어 있어야 한다(슈퍼유저). {@link #enable()} 뒤에 일어난 트랜잭션만 센다.
 */
public final class LockedRowCounter {

  /** 트랜잭션 하나의 결과: 락 순서대로의 테이블별 행 수. */
  public record Result(String thread, Map<String, Long> lockedRows) {}

  private static final Pattern TABLE_NAME = Pattern.compile("[a-z_][a-z0-9_]*");
  private static final ConcurrentLinkedQueue<Result> RESULTS = new ConcurrentLinkedQueue<>();
  private static final ThreadLocal<Set<String>> TABLES = ThreadLocal.withInitial(LinkedHashSet::new);
  private static volatile boolean enabled;

  private LockedRowCounter() {}

  public static void enable() {
    RESULTS.clear();
    enabled = true;
  }

  public static void disable() {
    enabled = false;
    TABLES.remove();
  }

  public static List<Result> results() {
    return new ArrayList<>(RESULTS);
  }

  /** 문장 하나가 끝났을 때 부른다. 락 문장이면 그 테이블을 기억한다. */
  static void noteStatement(Stmt stmt) {
    if (enabled && stmt.lock() && TABLE_NAME.matcher(stmt.table()).matches()) {
      TABLES.get().add(stmt.table());
    }
  }

  /** 트랜잭션 시작·끝에서 부른다. 기억한 테이블을 비운다. */
  static void reset() {
    if (enabled) {
      TABLES.get().clear();
    }
  }

  /** 커밋 직전에 부른다. 같은 연결로 센다. */
  static void countBeforeCommit(Connection connection) {
    if (!enabled) {
      return;
    }
    Set<String> tables = TABLES.get();
    if (tables.isEmpty()) {
      return;
    }
    Map<String, Long> rows = new LinkedHashMap<>();
    try {
      for (String table : tables) {
        String sql =
            "select count(*) from generate_series(0, pg_relation_size('" + table + "') / 8192 - 1) p,"
                + " lateral heap_page_items(get_raw_page('" + table + "', p::int)) i"
                + " where i.t_xmax::text = pg_current_xact_id()::xid::text"
                + " and i.t_xmin::text <> pg_current_xact_id()::xid::text";
        try (PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet rs = statement.executeQuery()) {
          rows.put(table, rs.next() ? rs.getLong(1) : 0L);
        }
      }
    } catch (SQLException e) {
      rows.put("(오류)", -1L);
    }
    RESULTS.add(new Result(Thread.currentThread().getName(), rows));
    tables.clear();
  }
}
