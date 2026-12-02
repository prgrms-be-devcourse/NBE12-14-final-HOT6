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
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * S4~S6. 정산·해지가 겹치는 예외 상황에서도 돈이 틀리지 않는가.
 *
 * <ul>
 *   <li>S6-accuracy: 일부 점주의 계좌가 없어 지급이 실패하는 상태에서 월 지급을 동시에 여러 번 실행한다. 계좌가 있는 가맹점은 한 번만 지급되고, 실패한 가맹점은
 *       대기로 남으며, 계좌를 만든 뒤 다시 실행하면 지급 완료가 된다
 * </ul>
 *
 * <p>월 지급은 달과 상관없이 대기 중인 모든 건을 지급한다. 측정용 DB 에 이전 실행이 남긴 대기 건이 있으면 실패 횟수에 섞이므로, 실패 횟수는 확인하지 않고 이번 라운드가
 * 만든 가맹점의 상태만 확인한다.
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
class SettlementEdgeCasePerfTest {

  private static final int MERCHANTS = 5;
  private static final int WITHOUT_ACCOUNT = 2;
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
  @DisplayName("S6-accuracy 일부 가맹점의 지급 실패 중 동시 월 지급: 성공 건은 1번, 실패 건은 대기, 재실행하면 지급")
  void S6_지급_실패_중_동시_월지급() {
    String base = "S6-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S6");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "merchants", MERCHANTS);
      conditions.put("withoutAccount", WITHOUT_ACCOUNT);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "t" + n,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> payoutFailureRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round payoutFailureRound(PerfObserver observer, String base, int n) {
    MonthPlan plan = fixture.prepareMonth(MERCHANTS, WITHOUT_ACCOUNT);
    MonthlySettlementRunResult creation = monthlyService.createMissing(plan.month());
    if (creation.created() != MERCHANTS || creation.failed() != 0) {
      throw new IllegalStateException("준비용 월 정산 건 생성이 기대와 다릅니다: " + creation);
    }

    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tasks.add(
          Task.of(
              "pay",
              () -> {
                monthlyService.payPending(plan.month());
                return ConcurrentRunner.OK;
              }));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long matched = result.counts("pay").getOrDefault(ConcurrentRunner.OK, 0L);
          Map<String, Object> metrics = session.finish(base, n, result, matched);

          boolean healthyPaidOnce = true;
          boolean failedStayPending = true;
          Map<Long, MonthlyRow> rows = new LinkedHashMap<>();
          for (MonthlyRow row : fixture.monthlySettlements(plan.month())) {
            rows.put(row.merchantId(), row);
          }
          for (Map.Entry<Long, Payee> e : plan.payees().entrySet()) {
            Payee payee = e.getValue();
            MonthlyRow row = rows.get(e.getKey());
            if (plan.accountless().contains(payee.ownerId())) {
              failedStayPending &=
                  row != null && MonthlySettlementStatus.PENDING.name().equals(row.status());
            } else {
              healthyPaidOnce &=
                  row != null
                      && MonthlySettlementStatus.PAID.name().equals(row.status())
                      && fixture.accountBalance(payee.ownerId()) == payee.payout()
                      && fixture.payoutLines(payee.ownerId()) == 1;
            }
          }

          for (Long ownerId : plan.accountless()) {
            fixture.openAccount(ownerId);
          }
          monthlyService.payPending(plan.month());
          boolean retriedAllPaidOnce = true;
          for (MonthlyRow row : fixture.monthlySettlements(plan.month())) {
            retriedAllPaidOnce &= MonthlySettlementStatus.PAID.name().equals(row.status());
          }
          for (Payee payee : plan.payees().values()) {
            retriedAllPaidOnce &=
                fixture.accountBalance(payee.ownerId()) == payee.payout()
                    && fixture.payoutLines(payee.ownerId()) == 1;
          }

          boolean ok =
              healthyPaidOnce && failedStayPending && retriedAllPaidOnce && matched == n;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "healthyPaidOnce", healthyPaidOnce,
                      "failedStayPending", failedStayPending,
                      "retriedAllPaidOnce", retriedAllPaidOnce));
          checks.putAll(metrics);
          return checks;
        });
  }
}
