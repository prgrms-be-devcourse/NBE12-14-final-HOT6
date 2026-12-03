package com.back.nbe1214finalhot6.domain.settlement.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.settlement.dto.MonthlySettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.perf.ScaleDataFixture.Loaded;
import com.back.nbe1214finalhot6.domain.settlement.perf.ScaleDataFixture.LoadedMonth;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Row;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
import com.back.nbe1214finalhot6.domain.settlement.service.MonthlySettlementService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * S7. 하루 결제가 많아져도 일 정산이 제시간에 끝나고 금액이 맞는가.
 *
 * <p>결제 행만 대량으로 넣고(지갑·원장 없음) 일 정산을 한 스레드로 한 번 실행한다. 규모(결제 수)를 바꿔 가며 소요 시간이 어떻게 늘어나는지 본다. 조건 이름은 {@code
 * n<결제 수>}(S7-scale, 가맹점 50곳 고정) 또는 {@code m<가맹점 수>}(S7-merchants, 가맹점당 결제 100건) 이다. 불변 조건: 정산 줄 수 = 가맹점 수, 줄마다 매출·취소·확정액이 기대값과 같음, 실패 0. 넣은 행은 라운드가 끝나면 지운다.
 *
 * <p>S8-scale 은 가맹점 K곳의 한 달치 일 정산 줄을 SQL 로 넣고 월 정산(건 생성과 지급)을 한 스레드로 실행한다. 월 지급은 일 정산 줄을 합산하고 가맹점마다 점주 계좌에
 * 입금하므로 규모는 가맹점 수다. 불변 조건: 월 정산 줄 수 = 가맹점 수, 모두 지급 완료와 기대 금액, 점주 계좌 잔액 = 지급액, 원장 지급 줄 = 가맹점 수. 건 생성과 지급을 따로 잰다.
 *
 * <p>커넥션 풀은 운영 기본값과 같은 10 으로 고정한다. 진단 실행의 지연은 측정값으로 쓰지 않는다.
 */
@Tag("perf")
@IntegrationTest
@Import({SettlementPerfFixture.class, ScaleDataFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class SettlementScalePerfTest {

  private static final int MERCHANTS = 50;
  private static final int[] SCALES = {10_000, 50_000, 100_000};
  private static final int[] MERCHANT_SCALES = {100, 500, 2_000};
  private static final int PAYMENTS_PER_MERCHANT = 100;
  private static final int[] MONTHLY_SCALES = {100, 500, 1_000};
  private static final Duration TIMEOUT = Duration.ofMinutes(10);

  @Autowired SettlementPerfFixture fixture;
  @Autowired ScaleDataFixture scaleData;
  @Autowired DailySettlementService settlementService;
  @Autowired MonthlySettlementService monthlyService;
  @Autowired DataSource dataSource;

  Environment env;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("S7-scale 하루 결제 1만·5만·10만 건의 일 정산: 가맹점당 1건, 금액 일치, 소요 시간 기록")
  void S7_일_정산_규모() {
    String base = "S7-scale";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S7");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int payments : SCALES) {
      Map<String, Object> conditions = scaleConditions("merchants", MERCHANTS);
      conditions.put("payments", payments);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "n" + payments,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> round(observer, base, MERCHANTS, payments)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S7-merchants 가맹점 100·500·2,000곳의 일 정산: 가맹점당 1건, 금액 일치, 소요 시간 기록")
  void S7_가맹점_규모() {
    String base = "S7-merchants";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S7");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int merchants : MERCHANT_SCALES) {
      int payments = merchants * PAYMENTS_PER_MERCHANT;
      Map<String, Object> conditions = scaleConditions("merchants", merchants);
      conditions.put("payments", payments);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "m" + merchants,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> round(observer, base, merchants, payments)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S8-scale 가맹점 100·500·1,000곳의 월 지급: 가맹점당 1건·1번 입금, 소요 시간 기록")
  void S8_월_지급_규모() {
    String base = "S8-scale";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S8");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int merchants : MONTHLY_SCALES) {
      Map<String, Object> conditions = scaleConditions("merchants", merchants);
      conditions.put("dailyRowsPerMerchant", ScaleDataFixture.DAYS_PER_MONTH);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "m" + merchants,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> monthlyRound(observer, base, merchants)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round monthlyRound(PerfObserver observer, String base, int merchants) {
    LoadedMonth loaded = scaleData.loadMonth(merchants);
    AtomicLong created = new AtomicLong();
    AtomicLong paid = new AtomicLong();
    AtomicLong failed = new AtomicLong();
    AtomicLong createMs = new AtomicLong();
    AtomicLong payMs = new AtomicLong();

    List<Task> tasks = new ArrayList<>();
    tasks.add(
        Task.of(
            "settle",
            () -> {
              long t0 = System.nanoTime();
              MonthlySettlementRunResult c = monthlyService.createMissing(loaded.month());
              long t1 = System.nanoTime();
              MonthlySettlementRunResult p = monthlyService.payPending(loaded.month());
              long t2 = System.nanoTime();
              createMs.set((t1 - t0) / 1_000_000);
              payMs.set((t2 - t1) / 1_000_000);
              created.addAndGet(c.created());
              paid.addAndGet(p.paid());
              failed.addAndGet(c.failed() + p.failed());
              return failed.get() == 0 ? ConcurrentRunner.OK : "FAILED";
            }));

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          try {
            long matched = result.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L);
            Map<String, Object> common = session.finish(base, 1, result, matched);
            long[] outcome = scaleData.monthlyOutcome(loaded);
            boolean ok =
                outcome[0] == merchants
                    && outcome[1] == merchants
                    && outcome[2] == merchants
                    && outcome[3] == merchants
                    && created.get() == merchants
                    && paid.get() == merchants
                    && failed.get() == 0
                    && matched == 1;
            Map<String, Object> checks =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "settlementRows", outcome[0],
                        "paidRowsWithExpectedAmount", outcome[1],
                        "accountsWithExpectedBalance", outcome[2],
                        "payoutLines", outcome[3],
                        "expected", merchants,
                        "created", created.get(),
                        "paid", paid.get(),
                        "failed", failed.get(),
                        "createMs", createMs.get(),
                        "payMs", payMs.get()));
            checks.putAll(common);
            return checks;
          } finally {
            scaleData.cleanUpMonth(loaded);
          }
        });
  }

  private Round round(PerfObserver observer, String base, int merchants, int payments) {
    Loaded loaded = scaleData.loadDay(merchants, payments);
    AtomicLong created = new AtomicLong();
    AtomicLong failed = new AtomicLong();

    List<Task> tasks = new ArrayList<>();
    tasks.add(
        Task.of(
            "settle",
            () -> {
              SettlementRunResult r = settlementService.settle(loaded.date());
              created.addAndGet(r.created());
              failed.addAndGet(r.failed());
              return r.failed() == 0 ? ConcurrentRunner.OK : "FAILED";
            }));

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          try {
            long matched = result.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L);
            Map<String, Object> common = session.finish(base, 1, result, matched);
            List<Row> rows = fixture.settlements(loaded.date());
            boolean amountsMatch = loaded.plan().matches(rows);
            boolean ok =
                amountsMatch && created.get() == merchants && failed.get() == 0 && matched == 1;
            Map<String, Object> checks =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "payments", payments,
                        "settlementRows", rows.size(),
                        "expectedRows", merchants,
                        "amountsMatch", amountsMatch,
                        "created", created.get(),
                        "failed", failed.get()));
            checks.putAll(common);
            return checks;
          } finally {
            scaleData.cleanUp(loaded);
          }
        });
  }

  /** 규모 측정은 스레드 수가 아니라 규모로 묶어 요약하므로 조건에서 threads 를 뺀다. */
  private static Map<String, Object> scaleConditions(Object... pairs) {
    Map<String, Object> conditions = PerfObserver.conditions(1, pairs);
    conditions.remove("threads");
    return conditions;
  }
}
