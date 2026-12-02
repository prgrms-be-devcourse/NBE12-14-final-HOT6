package com.back.nbe1214finalhot6.support.perf.stmt;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Event;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Kind;
import com.back.nbe1214finalhot6.support.perf.stmt.TxAnalyzer.Tx;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 손으로 만든 기록(정답을 아는 입력)으로 집계가 맞는지 본다. DB 가 필요 없다. */
class TxAnalyzerTest {

  private static final long MS = 1_000_000L;

  private static Event sql(long conn, long startMs, long endMs, String sql) {
    return new Event(conn, "t", Kind.SQL, startMs * MS, endMs * MS, sql);
  }

  private static Event marker(long conn, Kind kind, long startMs, long endMs) {
    return new Event(conn, "t", kind, startMs * MS, endMs * MS, null);
  }

  @Test
  @DisplayName("테이블 이름과 락 문장 판정")
  void 테이블과_락_판정() {
    assertThat(TxAnalyzer.stmt(sql(1, 0, 1, "select w1_0.id from wallets w1_0 where w1_0.id=? for no key update")))
        .satisfies(
            s -> {
              assertThat(s.table()).isEqualTo("wallets");
              assertThat(s.lock()).isTrue();
            });
    assertThat(TxAnalyzer.stmt(sql(1, 0, 1, "update cashback_annual_budget set reserved=reserved+? where budget_year=?")))
        .satisfies(
            s -> {
              assertThat(s.table()).isEqualTo("cashback_annual_budget");
              assertThat(s.lock()).isTrue();
            });
    assertThat(TxAnalyzer.stmt(sql(1, 0, 1, "select * from payments where id=?")).lock()).isFalse();
    assertThat(TxAnalyzer.stmt(sql(1, 0, 1, "insert into wallet_transactions (id) values (?)")).table())
        .isEqualTo("wallet_transactions");
    assertThat(TxAnalyzer.stmt(sql(1, 0, 1, "select pg_sleep(0.2)")).table()).isEqualTo("(none)");
  }

  @Test
  @DisplayName("트랜잭션: 길이, 문장 수, 락 순서, 잠금 보유 시간")
  void 트랜잭션_집계() {
    // 0ms 시작: 지갑 잠금(0~5), 예산 잠금(10~12), 적립 INSERT(12~14), 커밋(20~21)
    List<Event> events =
        List.of(
            marker(1, Kind.BEGIN, 0, 0),
            sql(1, 0, 5, "select id from wallets where id=? for update"),
            sql(1, 10, 12, "update cashback_monthly_budget set reserved=reserved+? where id=?"),
            sql(1, 12, 14, "insert into cashback_earning (id) values (?)"),
            marker(1, Kind.COMMIT, 20, 21));

    List<Tx> txs = TxAnalyzer.transactions(events);

    assertThat(txs).hasSize(1);
    Tx tx = txs.get(0);
    assertThat(tx.finished()).isTrue();
    assertThat(tx.totalNanos()).isEqualTo(21 * MS);
    assertThat(tx.stmts()).hasSize(3);
    assertThat(tx.lockOrder()).containsExactly("wallets", "cashback_monthly_budget");
    // 보유 = 처음 잠근 문장이 끝난 시각 ~ 커밋 끝: 지갑 21-5=16ms, 예산 21-12=9ms
    assertThat(tx.lockHoldNanos().get("wallets")).isEqualTo(16 * MS);
    assertThat(tx.lockHoldNanos().get("cashback_monthly_budget")).isEqualTo(9 * MS);
  }

  @Test
  @DisplayName("요약: 같은 락 순서끼리 묶고, 구간·커밋·앱 시간을 나눈다")
  @SuppressWarnings("unchecked")
  void 요약() {
    List<Event> events =
        List.of(
            marker(1, Kind.BEGIN, 0, 0),
            sql(1, 0, 5, "select id from wallets where id=? for update"),
            sql(1, 10, 12, "insert into wallet_transactions (id) values (?)"),
            marker(1, Kind.COMMIT, 20, 21),
            marker(2, Kind.BEGIN, 100, 100),
            sql(2, 100, 103, "select * from payments where id=?"), // 락 없는 읽기
            marker(2, Kind.COMMIT, 110, 111),
            sql(3, 200, 202, "update qr_codes set status=? where token=?")); // 자동 커밋 한 문장

    Map<String, Object> summary = TxAnalyzer.summarize(TxAnalyzer.transactions(events));

    assertThat(summary.get("transactions")).isEqualTo(3);
    Map<String, Object> paths = (Map<String, Object>) summary.get("paths");
    assertThat(paths.keySet()).containsExactlyInAnyOrder("wallets", "(락 없음)", "qr_codes");
    Map<String, Object> wallets = (Map<String, Object>) paths.get("wallets");
    assertThat(((Map<String, Object>) wallets.get("tx_ms")).get("p50")).isEqualTo(21.0);
    assertThat(((Map<String, Object>) wallets.get("stmt_per_req")).get("p50")).isEqualTo(2.0);
    Map<String, Object> segments = (Map<String, Object>) wallets.get("segment_ms");
    assertThat(((Map<String, Object>) segments.get("wallets")).get("p50")).isEqualTo(5.0);
    assertThat(((Map<String, Object>) segments.get("wallet_transactions")).get("p50")).isEqualTo(2.0);
    assertThat(((Map<String, Object>) segments.get("(commit)")).get("p50")).isEqualTo(1.0);
    // 21 - (5 + 2) - 1 = 13ms 가 문장 사이 앱 시간
    assertThat(((Map<String, Object>) segments.get("(문장 사이 앱 시간)")).get("p50")).isEqualTo(13.0);
  }

  @Test
  @DisplayName("끝나지 않은 트랜잭션은 요약에서 뺀다")
  void 끝나지_않은_것() {
    List<Event> events =
        List.of(marker(1, Kind.BEGIN, 0, 0), sql(1, 0, 5, "select id from wallets where id=? for update"));

    Map<String, Object> summary = TxAnalyzer.summarize(TxAnalyzer.transactions(events));

    assertThat(summary.get("transactions")).isEqualTo(0);
    assertThat(summary.get("unfinished")).isEqualTo(1);
  }
}
