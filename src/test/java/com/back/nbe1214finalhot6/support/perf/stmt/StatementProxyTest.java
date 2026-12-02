package com.back.nbe1214finalhot6.support.perf.stmt;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Event;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Kind;
import com.back.nbe1214finalhot6.support.perf.stmt.TxAnalyzer.Tx;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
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
 * 문장 계측이 정답을 아는 입력에서 맞는 값을 내는지, 그리고 JPA(Hibernate) 경로의 문장도 찍히는지 확인한다. 도구를 믿으려면 먼저 이 확인이
 * 필요하다.
 */
@Tag("perf")
@IntegrationTest
@Import({StatementProxyConfig.class, PerfFixture.class})
@TestPropertySource(properties = "perf.proxy=true")
class StatementProxyTest {

  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired PerfFixture fixture;
  @Autowired WalletService walletService;

  @BeforeEach
  void setUp() {
    StatementCapture.begin();
  }

  @Test
  @DisplayName("켜면 DataSource 가 프록시로 바뀌어 Hikari 가 아니게 된다 (풀은 unwrap 으로 찾는다)")
  void 켜면_프록시() throws Exception {
    assertThat(dataSource).isNotInstanceOf(HikariDataSource.class);
    assertThat(dataSource.isWrapperFor(HikariDataSource.class)).isTrue();
    // 결과 JSON 의 환경(poolSize)도 감싸진 상태에서 풀 크기를 읽는다(테스트 프로필 기본값 2)
    assertThat(com.back.nbe1214finalhot6.support.perf.PerfReport.environment(dataSource).poolSize()).isEqualTo(2);
  }

  @Test
  @DisplayName("0.2초 자는 문장은 0.2초로 기록된다")
  void 소요_시간() {
    jdbc.queryForObject("select pg_sleep(0.2) is not null", Boolean.class);

    List<Event> sql = StatementRecorder.snapshot().stream().filter(e -> e.kind() == Kind.SQL).toList();
    assertThat(sql).hasSize(1);
    double ms = sql.get(0).elapsedNanos() / 1_000_000.0;
    assertThat(ms).isBetween(200.0, 260.0);
  }

  @Test
  @DisplayName("락을 잡고 0.3초 더 쥐고 있다 커밋하면, 잠금 보유 시간이 0.3초대로 나온다")
  void 잠금_보유_시간() {
    Long walletId = fixture.wallet(1000);
    StatementCapture.begin();

    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              jdbc.queryForList("select id from wallet where id = ? for update", walletId);
              sleep(300);
            });

    List<Tx> txs = TxAnalyzer.transactions(StatementRecorder.snapshot());
    assertThat(txs).hasSize(1);
    Tx tx = txs.get(0);
    assertThat(tx.finished()).isTrue();
    assertThat(tx.lockOrder()).containsExactly("wallet");
    double holdMs = tx.lockHoldNanos().get("wallet") / 1_000_000.0;
    assertThat(holdMs).isBetween(300.0, 360.0);
  }

  @Test
  @DisplayName("롤백도 트랜잭션 끝으로 기록한다")
  void 롤백() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              jdbc.queryForObject("select 1", Integer.class);
              status.setRollbackOnly();
            });

    List<Tx> txs = TxAnalyzer.transactions(StatementRecorder.snapshot());
    assertThat(txs).hasSize(1);
    assertThat(txs.get(0).rolledBack()).isTrue();
  }

  @Test
  @DisplayName("JPA 경로: 지갑 입금은 지갑 행을 먼저 잠그고, 나머지 문장은 커밋 전에 나간다")
  void jpa_경로() {
    Long walletId = fixture.wallet(1000);
    StatementCapture.begin();

    walletService.credit(walletId, 500, WalletTransactionType.CHARGE, 987_654L);

    List<Tx> txs = TxAnalyzer.transactions(StatementRecorder.snapshot());
    assertThat(txs).hasSize(1);
    Tx tx = txs.get(0);
    assertThat(tx.finished()).isTrue();
    assertThat(tx.lockOrder().get(0)).isEqualTo("wallet"); // 합의한 락 순서의 지갑 단계
    assertThat(tx.stmts()).hasSizeGreaterThanOrEqualTo(3);
    assertThat(tx.stmts().stream().map(s -> s.table()).toList()).contains("wallet", "wallet_transaction");
    // flush 는 커밋 직전에 나간다: 마지막 문장이 끝난 뒤에 커밋이 시작한다
    assertThat(tx.endNanos()).isGreaterThan(tx.stmts().get(tx.stmts().size() - 1).endNanos());
  }

  @Test
  @DisplayName("결과 문서에 경로·구간·보유·쿼리 수가 들어간다")
  @SuppressWarnings("unchecked")
  void 문서() {
    Long walletId = fixture.wallet(1000);
    StatementCapture.begin();
    walletService.credit(walletId, 500, WalletTransactionType.CHARGE, 987_655L);

    Map<String, Object> doc =
        StatementCapture.document("T", "run-1", "label", Map.of("k", 1), StatementRecorder.snapshot());

    assertThat(doc.get("kind")).isEqualTo("diagnose");
    assertThat(doc.get("dropped")).isEqualTo(0L);
    Map<String, Object> paths = (Map<String, Object>) doc.get("paths");
    assertThat(paths).isNotEmpty();
    Map<String, Object> first = (Map<String, Object>) paths.values().iterator().next();
    assertThat(first).containsKeys("count", "tx_ms", "stmt_per_req", "lock_hold_ms", "segment_ms");
  }

  @Test
  @DisplayName("파일로 저장되고 같은 run 번호가 파일 이름에 들어간다")
  void 저장() throws Exception {
    String previous = System.getProperty("perf.outputDir");
    System.setProperty("perf.outputDir", "build/proxy-sample");
    try {
      Long walletId = fixture.wallet(1000);
      StatementCapture.begin();
      walletService.credit(walletId, 500, WalletTransactionType.CHARGE, 987_656L);

      java.nio.file.Path file = StatementCapture.save("T-sample", "20261202-99", "t1-r1", Map.of("threads", 1));

      assertThat(file).isNotNull().exists();
      assertThat(file.getFileName().toString()).isEqualTo("proxy-20261202-99-t1-r1.json");
    } finally {
      if (previous == null) {
        System.clearProperty("perf.outputDir");
      } else {
        System.setProperty("perf.outputDir", previous);
      }
    }
  }


  @Test
  @DisplayName("연결을 기다린 시간이 기록된다: 풀(2)을 0.3초 점유하면 세 번째 요청은 0.25초 이상 기다린다")
  void 풀_대기_시간() throws Exception {
    StatementCapture.begin();
    java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(2);
    java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
    java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(3);
    try {
      for (int i = 0; i < 2; i++) {
        futures.add(
            executor.submit(
                () -> {
                  try (java.sql.Connection c = dataSource.getConnection()) {
                    held.countDown();
                    Thread.sleep(300);
                  }
                  return null;
                }));
      }
      held.await();
      long begin = System.nanoTime();
      try (java.sql.Connection c = dataSource.getConnection()) {
        // 연결을 받자마자 닫는다
      }
      double waitedMs = (System.nanoTime() - begin) / 1_000_000.0;
      for (java.util.concurrent.Future<?> f : futures) {
        f.get();
      }

      List<Event> acquires =
          StatementRecorder.snapshot().stream().filter(e -> e.kind() == Kind.ACQUIRE).toList();
      assertThat(acquires).hasSize(3);
      double longest = acquires.stream().mapToDouble(e -> e.elapsedNanos() / 1_000_000.0).max().orElse(0);
      assertThat(longest).isBetween(250.0, 400.0);
      assertThat(waitedMs).isBetween(250.0, 400.0);
      assertThat(StatementCapture.document("T", "r", "l", Map.of(), StatementRecorder.snapshot()))
          .containsKey("pool_acquire_ms");
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("커밋 직전에 잡고 있는 행 수: 잠근 행 1개, 고친 행 1개, 안 건드린 테이블은 세지 않는다")
  void 잠그는_행_수() {
    jdbc.execute("create extension if not exists pageinspect");
    Long locked = fixture.wallet(1000);
    Long updated = fixture.wallet(1000);
    LockedRowCounter.enable();
    try {
      new TransactionTemplate(transactionManager)
          .executeWithoutResult(
              status -> {
                jdbc.queryForList("select id from wallet where id = ? for update", locked);
                jdbc.update("update wallet set balance = balance + 1 where id = ?", updated);
              });
      java.util.List<LockedRowCounter.Result> results = LockedRowCounter.results();

      assertThat(results).hasSize(1);
      assertThat(results.get(0).lockedRows()).containsExactly(Map.entry("wallet", 2L));
    } finally {
      LockedRowCounter.disable();
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
