package com.back.nbe1214finalhot6.domain.reconciliation.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationResult;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationStatus;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationType;
import com.back.nbe1214finalhot6.domain.reconciliation.service.ReconciliationService;
import com.back.nbe1214finalhot6.domain.settlement.dto.MonthlySettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Expected;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthPlan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthlyRow;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Paid;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.PayTicket;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Plan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Row;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
import com.back.nbe1214finalhot6.domain.settlement.service.MonthlySettlementService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * R1. 결제와 취소가 동시에 몰린 직후에도 일 정산과 원장 대사 11종이 모두 맞는가.
 *
 * <p>가맹점 5곳에 완료된 결제를 미리 만들어 두고, 스레드 N개로 새 결제와 기존 결제 취소를 동시에 실행한다. 동시 실행이 끝나면 시계를 다음 날로 옮겨 일 정산을 한 번
 * 돌리고 대사 11종을 실행한다. 시간은 동시 실행 구간만 잰다.
 *
 * <p>불변 조건: 결제·취소 요청이 모두 기대한 상태로 끝남, 정산 장부가 가맹점별 매출·취소·확정액과 같음, 새 결제 지갑의 잔액 0·취소된 결제 지갑의 잔액 환급, 대사 11종이 모두
 * MATCHED(ERROR 없음). 대사는 전체 DB 를 보므로 이 시나리오가 만든 데이터 밖의 불일치가 있으면 실패할 수 있다.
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
class ReconciliationConcurrencyPerfTest {

  private static final int MERCHANTS = 5;
  private static final long AMOUNT = 10_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "reconciliation/R1";

  @Autowired SettlementPerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentCancelService cancelService;
  @Autowired DailySettlementService settlementService;
  @Autowired MonthlySettlementService monthlyService;
  @Autowired ReconciliationService reconciliationService;
  @Autowired DataSource dataSource;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @Test
  @DisplayName("R1-accuracy 결제와 취소가 동시에 몰린 직후: 정산 장부와 대사 11종이 모두 일치")
  void R1_동시_결제_직후_대사() {
    String base = "R1-accuracy";
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions =
          PerfObserver.conditions(n, "merchants", MERCHANTS, "amount", AMOUNT);
      violations.addAll(
          PerfRounds.measure(
              scenario, "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("R2-accuracy 월 정산 동시 실행 직후: 월 지급 대사(10번)가 가맹점을 실제로 검사하고 11종이 모두 일치")
  void R2_월정산_직후_대사() {
    String base = "R2-accuracy";
    PerfObserver monthlyObserver = new PerfObserver(dataSource, "reconciliation/R2");
    String scenario = monthlyObserver.scenario(base);
    List<String> violations = new ArrayList<>();
    monthlyObserver.reset();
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
              () -> monthRound(monthlyObserver, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  /**
   * 한 달치 일 정산을 만들어 두고 월 정산(건 생성과 지급)을 스레드 n개로 동시에 실행한 직후, 그달 말일 기준으로 대사를 돌린다. 10번 대사는 월 정산이 있는 달을 실제로 봐야 하므로
   * 검사한 건수가 가맹점 수와 같은지도 확인한다(대상이 비어서 일치로 나오는 것을 막는다).
   */
  private Round monthRound(PerfObserver monthlyObserver, String base, int n) {
    MonthPlan plan = fixture.prepareMonth(MERCHANTS);
    AtomicLong created = new AtomicLong();
    AtomicLong failed = new AtomicLong();

    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tasks.add(
          Task.of(
              "settle",
              () -> {
                MonthlySettlementRunResult r = monthlyService.settle(plan.month());
                created.addAndGet(r.created());
                failed.addAndGet(r.failed());
                return r.failed() == 0 ? "OK" : "FAILED";
              }));
    }

    PerfObserver.Session session = monthlyObserver.begin();

    return Round.of(
        tasks,
        result -> {
          long matchedCalls = result.counts("settle").getOrDefault("OK", 0L);
          Map<String, Object> common = session.finish(base, n, result, matchedCalls);

          List<ReconciliationResult> reconciliation =
              reconciliationService.run(plan.month().atEndOfMonth());
          List<String> notMatched =
              reconciliation.stream()
                  .filter(r -> r.getStatus() != ReconciliationStatus.MATCHED)
                  .map(r -> r.getType() + ":" + r.getStatus())
                  .toList();
          long payoutChecked =
              reconciliation.stream()
                  .filter(r -> r.getType() == ReconciliationType.MONTHLY_PAYOUT)
                  .mapToLong(ReconciliationResult::getCheckedCount)
                  .sum();

          List<MonthlyRow> rows = fixture.monthlySettlements(plan.month());
          boolean amountsMatch = plan.matches(rows);
          boolean allPaid =
              rows.stream().allMatch(row -> MonthlySettlementStatus.PAID.name().equals(row.status()));
          boolean ok =
              matchedCalls == n
                  && created.get() == MERCHANTS
                  && failed.get() == 0
                  && amountsMatch
                  && allPaid
                  && reconciliation.size() == ReconciliationType.values().length
                  && notMatched.isEmpty()
                  && payoutChecked == MERCHANTS;

          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "settlementRows", rows.size(),
                      "amountsMatch", amountsMatch,
                      "allPaid", allPaid,
                      "created", created.get(),
                      "failed", failed.get(),
                      "reconciliationTypes", reconciliation.size(),
                      "reconciliationNotMatched", notMatched,
                      "monthlyPayoutChecked", payoutChecked,
                      "expectedMonthlyPayoutChecked", MERCHANTS));
          checks.putAll(common);
          return checks;
        });
  }

  /** n 은 전체 동시 요청 수다. 그중 5분의 1(최소 1건)이 취소이고 나머지는 새 결제다. */
  private Round round(String base, int n) {
    int cancels = Math.max(1, n / 5);
    int pays = n - cancels;

    LocalDate date = fixture.startDay();
    List<Long> merchantIds = new ArrayList<>();
    for (int m = 1; m <= MERCHANTS; m++) {
      merchantIds.add(fixture.newMerchant(null, m));
    }

    long[] paymentTotal = new long[MERCHANTS];
    long[] cancelTotal = new long[MERCHANTS];
    List<Paid> existing = new ArrayList<>();
    List<Task> tasks = new ArrayList<>();
    for (int j = 0; j < cancels; j++) {
      int slot = j % MERCHANTS;
      Long merchantId = merchantIds.get(slot);
      Paid paid = fixture.pay(merchantId, AMOUNT);
      existing.add(paid);
      paymentTotal[slot] += AMOUNT;
      cancelTotal[slot] += AMOUNT;
      tasks.add(
          Task.of("cancel", () -> cancelService.cancel(merchantId, paid.paymentId()).status().name()));
    }
    List<PayTicket> tickets = new ArrayList<>();
    for (int i = 0; i < pays; i++) {
      int slot = i % MERCHANTS;
      PayTicket ticket = fixture.ticket(merchantIds.get(slot), AMOUNT);
      tickets.add(ticket);
      paymentTotal[slot] += AMOUNT;
      tasks.add(
          Task.of(
              "pay",
              () ->
                  paymentFacade
                      .pay(UUID.randomUUID().toString(), fixture.request(ticket))
                      .status()
                      .name()));
    }
    Map<Long, Expected> expected = new LinkedHashMap<>();
    for (int slot = 0; slot < MERCHANTS; slot++) {
      if (paymentTotal[slot] > 0 || cancelTotal[slot] > 0) {
        expected.put(merchantIds.get(slot), new Expected(paymentTotal[slot], cancelTotal[slot]));
      }
    }
    Plan plan = new Plan(date, expected);

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long completed = result.counts("pay").getOrDefault("COMPLETED", 0L);
          long canceled = result.counts("cancel").getOrDefault("CANCELED", 0L);
          // 시간 측정과 같은 구간의 공통 지표를 먼저 거둔다. 아래 정산·대사는 측정 밖이다
          Map<String, Object> common = session.finish(base, n, result, completed + canceled);

          fixture.moveToNextDay(date);
          SettlementRunResult daily = settlementService.settle(date);
          List<ReconciliationResult> reconciliation = reconciliationService.run(date);

          List<Row> rows = fixture.settlements(date);
          boolean settlementOk =
              plan.matches(rows) && daily.created() == expected.size() && daily.failed() == 0;
          List<String> notMatched =
              reconciliation.stream()
                  .filter(r -> r.getStatus() != ReconciliationStatus.MATCHED)
                  .map(r -> r.getType() + ":" + r.getStatus())
                  .toList();
          boolean reconciliationOk =
              reconciliation.size() == ReconciliationType.values().length && notMatched.isEmpty();
          boolean balancesOk =
              tickets.stream().allMatch(t -> fixture.balance(t.walletId()) == 0)
                  && existing.stream().allMatch(p -> fixture.balance(p.walletId()) == AMOUNT);

          boolean ok =
              completed == pays
                  && canceled == cancels
                  && settlementOk
                  && reconciliationOk
                  && balancesOk;

          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "completedPayments", completed,
                      "expectedCompleted", pays,
                      "canceledPayments", canceled,
                      "expectedCanceled", cancels,
                      "settlementOk", settlementOk,
                      "balancesOk", balancesOk,
                      "reconciliationTypes", reconciliation.size(),
                      "reconciliationNotMatched", notMatched));
          checks.putAll(common);
          return checks;
        });
  }
}
