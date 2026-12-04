package com.back.nbe1214finalhot6.domain.settlement.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.settlement.dto.MonthlySettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthPlan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthlyRow;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Payee;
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
import java.util.function.BiFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * S2·S3. 월 정산이 동시에 여러 번 실행돼도 점주에게 한 번만 지급되는가.
 *
 * <ul>
 *   <li>S2-accuracy: 스레드 N개가 같은 달의 월 정산(건 생성 + 지급)을 동시에 실행한다. 막는 장치는 (가맹점, 정산월) 유니크 제약
 *   <li>S3-accuracy: 월 정산 건을 먼저 만들어 두고, 스레드 N개가 같은 건들을 동시에 지급한다. 막는 장치는 정산 건 행 비관적 락과 지급 완료 확인, 계좌 원장의
 *       (종류, 참조 키) 유니크 제약
 * </ul>
 *
 * <p>불변 조건: 월 정산 줄 수 = 가맹점 수, 지급액 = 일 정산 확정액, 모두 지급 완료, 점주 계좌 잔액 = 지급액(한 번만 입금), 계좌 원장의 지급 줄 수 = 1, 실패 0.
 * S2 는 새로 만든 건 수의 합 = 가맹점 수도 확인한다. 지급 건수({@code paid})는 이미 지급된 건을 넘긴 것도 세므로 확인하지 않고 기록만 한다.
 *
 * <p>커넥션 풀은 운영 기본값과 같은 10 으로 고정한다. 진단 실행의 지연·처리량은 측정값으로 쓰지 않는다.
 */
@Tag("perf")
@IntegrationTest
@Import({SettlementPerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class SettlementMonthlyConcurrencyPerfTest {

  private static final int MERCHANTS = 5;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);

  @Autowired SettlementPerfFixture fixture;
  @Autowired MonthlySettlementService monthlyService;
  @Autowired DataSource dataSource;

  Environment env;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("S2-accuracy 같은 달 월 정산 동시 실행: 가맹점당 1건, 지급 1번")
  void S2_같은_달_동시_월정산() {
    run("S2-accuracy", "settlement/S2", false);
  }

  @Test
  @DisplayName("S3-accuracy 같은 월 정산 건 동시 지급: 점주 계좌 입금 1번")
  void S3_같은_건_동시_지급() {
    run("S3-accuracy", "settlement/S3", true);
  }

  private void run(String base, String dir, boolean createFirst) {
    PerfObserver observer = new PerfObserver(dataSource, dir);
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "merchants", MERCHANTS);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "t" + n,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> round(observer, base, n, createFirst)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  /** @param createFirst true 면 월 정산 건을 먼저 만들어 두고 지급만 동시에 실행한다(S3) */
  private Round round(PerfObserver observer, String base, int n, boolean createFirst) {
    MonthPlan plan = fixture.prepareMonth(MERCHANTS);
    if (createFirst) {
      MonthlySettlementRunResult creation = monthlyService.createMissing(plan.month());
      if (creation.created() != MERCHANTS || creation.failed() != 0) {
        throw new IllegalStateException("준비용 월 정산 건 생성이 기대와 다릅니다: " + creation);
      }
    }

    AtomicLong created = new AtomicLong();
    AtomicLong paid = new AtomicLong();
    AtomicLong failed = new AtomicLong();
    BiFunction<MonthlySettlementService, MonthPlan, MonthlySettlementRunResult> action =
        createFirst
            ? (service, p) -> service.payPending(p.month())
            : (service, p) -> service.settle(p.month());

    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tasks.add(
          Task.of(
              "settle",
              () -> {
                MonthlySettlementRunResult r = action.apply(monthlyService, plan);
                created.addAndGet(r.created());
                paid.addAndGet(r.paid());
                failed.addAndGet(r.failed());
                return r.failed() == 0 ? ConcurrentRunner.OK : "FAILED";
              }));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          List<MonthlyRow> rows = fixture.monthlySettlements(plan.month());
          boolean amountsMatch = plan.matches(rows);
          boolean allPaid =
              rows.stream().allMatch(row -> MonthlySettlementStatus.PAID.name().equals(row.status()));
          boolean balancesMatch = true;
          boolean linesMatch = true;
          for (Payee payee : plan.payees().values()) {
            balancesMatch &= fixture.accountBalance(payee.ownerId()) == payee.payout();
            linesMatch &= fixture.payoutLines(payee.ownerId()) == 1;
          }
          long matched = result.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L);
          boolean createdOk = createFirst || created.get() == MERCHANTS;
          boolean ok =
              amountsMatch
                  && allPaid
                  && balancesMatch
                  && linesMatch
                  && createdOk
                  && failed.get() == 0
                  && matched == n;

          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "settlementRows", rows.size(),
                      "expectedRows", MERCHANTS,
                      "amountsMatch", amountsMatch,
                      "allPaid", allPaid,
                      "balancesMatch", balancesMatch,
                      "payoutLinesOnce", linesMatch,
                      "created", created.get(),
                      "paidCalls", paid.get(),
                      "failed", failed.get()));
          checks.putAll(session.finish(base, n, result, matched));
          return checks;
        });
  }
}
