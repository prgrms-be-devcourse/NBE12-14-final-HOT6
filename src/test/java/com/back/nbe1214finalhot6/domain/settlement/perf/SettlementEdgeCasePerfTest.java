package com.back.nbe1214finalhot6.domain.settlement.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.dto.ClosureSettlementRunResult;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureService;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationResult;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationStatus;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationType;
import com.back.nbe1214finalhot6.domain.reconciliation.service.ReconciliationService;
import com.back.nbe1214finalhot6.domain.settlement.dto.MonthlySettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.CancelTarget;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Completed;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthPlan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthlyRow;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.PayTicket;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Payee;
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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 *   <li>S4-accuracy: 월 지급이 진행되는 동안 같은 가맹점의 결제를 취소한다. 취소는 다음 달 일 정산에 들어가므로 월 지급액은 그대로여야 하고, 취소를 반영한 일 정산과 대사
 *       11종도 맞아야 한다
 *   <li>S5-accuracy: 해지 신청과 같은 가맹점의 결제를 동시에 실행한다. 결제 자체는 가맹점 상태를 확인하지 않으므로 신청 뒤에 끝나는 결제가 있을 수 있다. 어느 쪽이든 완료된
 *       결제의 합이 해지 정산으로 점주에게 빠짐없이 지급되고 대사가 맞아야 한다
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
  private static final long NEXT_MONTH_SALES = 150_000L;
  private static final long BEFORE_CLOSURE_SALES = 50_000L;
  private static final long CLOSURE_PAY_AMOUNT = 10_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);

  @Autowired SettlementPerfFixture fixture;
  @Autowired MonthlySettlementService monthlyService;
  @Autowired DailySettlementService dailyService;
  @Autowired PaymentCancelService cancelService;
  @Autowired PaymentFacade paymentFacade;
  @Autowired MerchantClosureService closureService;
  @Autowired MerchantClosureSettlementService closureSettlementService;
  @Autowired ReconciliationService reconciliationService;
  @Autowired DataSource dataSource;

  Environment env;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("S4-accuracy 월 지급 중 결제 취소: 월 지급액 그대로, 취소는 다음 달 일 정산에 반영, 대사 11종 일치")
  void S4_월지급_중_취소() {
    String base = "S4-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S4");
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
              () -> cancelDuringPayoutRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S5-accuracy 해지 신청과 결제 동시 실행: 완료된 결제는 모두 해지 정산으로 지급, 대사 11종 일치")
  void S5_해지_신청과_결제() {
    String base = "S5-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S5");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "merchants", 1);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "t" + n,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> closureWithPaymentsRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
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

  private Round cancelDuringPayoutRound(PerfObserver observer, String base, int n) {
    MonthPlan plan = fixture.prepareMonth(MERCHANTS);
    MonthlySettlementRunResult creation = monthlyService.createMissing(plan.month());
    if (creation.created() != MERCHANTS || creation.failed() != 0) {
      throw new IllegalStateException("준비용 월 정산 건 생성이 기대와 다릅니다: " + creation);
    }

    Map<Long, CancelTarget> targets = new LinkedHashMap<>();
    for (Long merchantId : plan.payees().keySet()) {
      targets.put(merchantId, fixture.nextCancelable(merchantId));
      fixture.pay(merchantId, NEXT_MONTH_SALES);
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
    for (Map.Entry<Long, CancelTarget> e : targets.entrySet()) {
      tasks.add(
          Task.of(
              "cancel",
              () -> cancelService.cancel(e.getKey(), e.getValue().paymentId()).status().name()));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long payCalls = result.counts("pay").getOrDefault(ConcurrentRunner.OK, 0L);
          long canceled = result.counts("cancel").getOrDefault("CANCELED", 0L);
          Map<String, Object> metrics = session.finish(base, n, result, payCalls + canceled);

          List<MonthlyRow> rows = fixture.monthlySettlements(plan.month());
          boolean payoutOk = plan.matches(rows);
          boolean allPaid =
              rows.stream().allMatch(row -> MonthlySettlementStatus.PAID.name().equals(row.status()));
          boolean paidOnce = true;
          for (Payee payee : plan.payees().values()) {
            paidOnce &=
                fixture.accountBalance(payee.ownerId()) == payee.payout()
                    && fixture.payoutLines(payee.ownerId()) == 1;
          }

          LocalDate nextMonthFirst = plan.month().plusMonths(1).atDay(1);
          fixture.moveToNextDay(nextMonthFirst);
          dailyService.settle(nextMonthFirst);
          boolean cancelsSettled = true;
          Map<Long, Row> dailyRows = new LinkedHashMap<>();
          for (Row row : fixture.settlements(nextMonthFirst)) {
            dailyRows.put(row.merchantId(), row);
          }
          for (Map.Entry<Long, CancelTarget> e : targets.entrySet()) {
            Row row = dailyRows.get(e.getKey());
            cancelsSettled &=
                row != null
                    && row.paymentTotal() == NEXT_MONTH_SALES
                    && row.cancelTotal() == e.getValue().amount()
                    && row.carryOut() == 0;
          }

          List<ReconciliationResult> reconciliation = reconciliationService.run(nextMonthFirst);
          List<String> notMatched = notMatched(reconciliation);
          long payoutChecked = payoutChecked(reconciliation);

          boolean ok =
              payCalls == n
                  && canceled == targets.size()
                  && payoutOk
                  && allPaid
                  && paidOnce
                  && cancelsSettled
                  && reconciliation.size() == ReconciliationType.values().length
                  && notMatched.isEmpty()
                  && payoutChecked == MERCHANTS;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "payoutAmountsMatch", payoutOk,
                      "allPaid", allPaid,
                      "paidOnce", paidOnce,
                      "canceled", canceled,
                      "cancelsSettledNextMonth", cancelsSettled,
                      "reconciliationNotMatched", notMatched,
                      "monthlyPayoutChecked", payoutChecked,
                      "expectedMonthlyPayoutChecked", MERCHANTS));
          checks.putAll(metrics);
          return checks;
        });
  }

  private Round closureWithPaymentsRound(PerfObserver observer, String base, int n) {
    LocalDate date = fixture.startDay();
    Long ownerId = fixture.newOwnerId();
    fixture.openAccount(ownerId);
    Long merchantId = fixture.newMerchant(ownerId, 1);
    fixture.pay(merchantId, BEFORE_CLOSURE_SALES);

    List<PayTicket> tickets = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tickets.add(fixture.ticket(merchantId, CLOSURE_PAY_AMOUNT));
    }

    List<Task> tasks = new ArrayList<>();
    for (PayTicket ticket : tickets) {
      tasks.add(
          Task.of(
              "pay",
              () -> {
                try {
                  return paymentFacade
                      .pay(UUID.randomUUID().toString(), fixture.request(ticket))
                      .status()
                      .name();
                } catch (RuntimeException e) {
                  return "REJECTED";
                }
              }));
    }
    tasks.add(
        Task.of(
            "close",
            () -> {
              closureService.request(merchantId);
              return ConcurrentRunner.OK;
            }));

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long closeOk = result.counts("close").getOrDefault(ConcurrentRunner.OK, 0L);
          long completedCalls = result.counts("pay").getOrDefault("COMPLETED", 0L);
          long rejectedCalls = result.counts("pay").getOrDefault("REJECTED", 0L);
          Map<String, Object> metrics = session.finish(base, n, result, closeOk + completedCalls);

          Completed completed = fixture.completedPayments(merchantId);
          boolean closing = "CLOSING".equals(fixture.merchantStatus(merchantId));

          fixture.moveToNextDay(date);
          dailyService.settle(date);
          ClosureSettlementRunResult closure = closureSettlementService.run();
          boolean closed = "CLOSED".equals(fixture.merchantStatus(merchantId));
          boolean paidOut =
              fixture.accountBalance(ownerId) == completed.total()
                  && fixture.payoutLines(ownerId) == 1;

          List<ReconciliationResult> reconciliation = reconciliationService.run(date);
          List<String> notMatched = notMatched(reconciliation);

          boolean ok =
              closeOk == 1
                  && closing
                  && closed
                  && paidOut
                  && completedCalls + rejectedCalls == n
                  && reconciliation.size() == ReconciliationType.values().length
                  && notMatched.isEmpty();
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "closeRequests", closeOk,
                      "closingAfterRequest", closing,
                      "closedAfterSettlement", closed,
                      "paidOutEqualsCompleted", paidOut,
                      "completedPayments", completed.count(),
                      "completedTotal", completed.total(),
                      "completedAfterRequest", completedCalls,
                      "rejectedAfterRequest", rejectedCalls,
                      "closureHeld", closure.held(),
                      "closureDailyIncomplete", closure.dailyIncomplete(),
                      "reconciliationNotMatched", notMatched));
          checks.putAll(metrics);
          return checks;
        });
  }

  private static List<String> notMatched(List<ReconciliationResult> reconciliation) {
    return reconciliation.stream()
        .filter(r -> r.getStatus() != ReconciliationStatus.MATCHED)
        .map(r -> r.getType() + ":" + r.getStatus())
        .toList();
  }

  private static long payoutChecked(List<ReconciliationResult> reconciliation) {
    return reconciliation.stream()
        .filter(r -> r.getType() == ReconciliationType.MONTHLY_PAYOUT)
        .mapToLong(ReconciliationResult::getCheckedCount)
        .sum();
  }
}
