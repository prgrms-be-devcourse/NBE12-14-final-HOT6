package com.back.nbe1214finalhot6.domain.settlement.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureService;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentIdempotencyService;
import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFailureService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentTxService;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationResult;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationStatus;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationType;
import com.back.nbe1214finalhot6.domain.reconciliation.service.ReconciliationService;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Completed;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Expected;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthPlan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.MonthlyRow;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.PayTicket;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Payee;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Plan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Row;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementProcessor;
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
 * S9~S11. 자정 경계, 해지와 월 지급이 겹침, 중단된 일 정산 배치의 재개.
 *
 * <ul>
 *   <li>S9-accuracy: 해지 신청 전에 접수한 결제가 자정을 넘겨 완료를 시도한다. 결제는 접수(claim)와 본처리(tx) 두 단계라서 시계를 두 단계 사이에서 옮겨 재현한다. 본처리에서
 *       거절되어(#455) 청산되지 않는 금액이 없고 대사가 모두 일치해야 한다
 *   <li>S12-accuracy: S9 를 여러 건으로 늘린 전후 비교용이다. 해지 신청 전에 접수한 결제 중 절반(n건)은 자정 전에, 나머지 n건은 자정 뒤에 동시에 완료를 시도한다. 통과 조건은 처리 방식과
 *       상관없이 "완료된 결제 금액 = 점주 입금액, 대사 모두 일치, 자정 전 결제는 모두 완료" 라서 #455 수정 전에는 실패한다
 *   <li>S10-accuracy: 해지 정산과 월 지급이 같은 가맹점의 지급 대기 건을 동시에 지급한다. 입금은 건당 한 번이어야 한다
 *   <li>S11-accuracy: 일 정산이 일부 가맹점만 처리된 채 중단된 뒤, 재실행이 동시에 여러 번 들어온다. 처리된 가맹점은 건너뛰고 나머지만 만들어야 한다
 * </ul>
 *
 * <p>S9 는 수정이 깨지면 청산되지 않은 돈이 남아 해지 대사(11번)가 이후 모든 대사에 영향을 준다. 그래서 라운드가 끝나면 해지 기록을 지우고 가맹점을 영업 중으로 되돌린다.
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
class SettlementBoundaryPerfTest {

  private static final int MERCHANTS = 5;
  private static final long EARLY_SALES = 50_000L;
  private static final long LATE_PAYMENT = 10_000L;
  private static final long CLOSURE_MONTH_SALES = 20_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);

  @Autowired SettlementPerfFixture fixture;
  @Autowired PaymentIdempotencyService idempotencyService;
  @Autowired PaymentTxService txService;
  @Autowired PaymentFailureService failureService;
  @Autowired MerchantClosureService closureService;
  @Autowired MerchantClosureSettlementService closureSettlementService;
  @Autowired DailySettlementService dailyService;
  @Autowired DailySettlementProcessor dailyProcessor;
  @Autowired MonthlySettlementService monthlyService;
  @Autowired ReconciliationService reconciliationService;
  @Autowired DataSource dataSource;

  Environment env;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("S9-accuracy 해지 신청 전 접수·자정 뒤 완료 시도한 결제: 거절되고 미청산 금액 0원, 대사 11종 일치")
  void S9_자정을_넘긴_결제와_해지() {
    String base = "S9-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S9");
    List<String> violations = new ArrayList<>();
    observer.reset();
    Map<String, Object> conditions = PerfObserver.conditions(1);
    violations.addAll(
        PerfRounds.measure(
            observer.scenario(base),
            "t1",
            conditions,
            PerfRounds.rounds(),
            true,
            TIMEOUT,
            env,
            () -> midnightRound(observer, base)));
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S12-accuracy 자정 전·후에 완료되는 결제 여러 건과 해지: 미청산 금액 0원, 자정 전 결제는 모두 완료, 대사 일치")
  void S12_자정_전후_결제_여러_건과_해지() {
    String base = "S12-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S12");
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      violations.addAll(
          PerfRounds.measure(
              observer.scenario(base),
              "t" + n,
              PerfObserver.conditions(n),
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> midnightManyRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S10-accuracy 해지 정산과 월 지급이 같은 대기 건을 동시에 지급: 입금은 건당 1번, 대사 11종 일치")
  void S10_해지_정산과_월지급() {
    String base = "S10-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S10");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "t" + n,
              PerfObserver.conditions(n),
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> closurePayoutRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("S11-accuracy 중단된 일 정산 배치의 동시 재실행: 처리된 가맹점은 건너뛰고 나머지만 생성, 대사 11종 일치")
  void S11_중단된_배치_재개() {
    String base = "S11-accuracy";
    PerfObserver observer = new PerfObserver(dataSource, "settlement/S11");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "t" + n,
              PerfObserver.conditions(n, "merchants", MERCHANTS),
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> resumeRound(observer, base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round midnightRound(PerfObserver observer, String base) {
    LocalDate date = fixture.startDay();
    Long ownerId = fixture.newOwnerId();
    fixture.openAccount(ownerId);
    Long merchantId = fixture.newMerchant(ownerId, 1);
    fixture.pay(merchantId, EARLY_SALES);

    fixture.at(date.atTime(23, 58));
    PayTicket ticket = fixture.ticket(merchantId, LATE_PAYMENT);
    fixture.at(date.atTime(23, 59));
    PaymentResponse claimed = idempotencyService.claim(UUID.randomUUID().toString(), fixture.request(ticket));
    closureService.request(merchantId);

    Map<String, Object> observed = new LinkedHashMap<>();
    List<Task> tasks = new ArrayList<>();
    tasks.add(
        Task.of(
            "midnight",
            () -> {
              fixture.at(date.plusDays(1).atTime(0, 0, 30));
              try {
                observed.put("lateStatus", txService.tx(claimed.paymentId()).status().name());
              } catch (BusinessException e) {
                // 실제 흐름(PaymentFacade)처럼 실패를 기록한다
                failureService.failure(claimed.paymentId(), e.getErrorCode().getCode());
                observed.put("lateStatus", "REJECTED:" + e.getErrorCode().getCode());
              } catch (RuntimeException e) {
                observed.put("lateStatus", "ERROR:" + e.getClass().getSimpleName());
              }
              fixture.moveToNextDay(date);
              dailyService.settle(date);
              closureSettlementService.run();
              observed.put("notMatchedAtClosureDate", notMatched(reconciliationService.run(date)));
              fixture.moveToNextDay(date.plusDays(1));
              dailyService.settle(date.plusDays(1));
              observed.put(
                  "notMatchedNextDay", notMatched(reconciliationService.run(date.plusDays(1))));
              return ConcurrentRunner.OK;
            }));

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          try {
            long matched = result.counts("midnight").getOrDefault(ConcurrentRunner.OK, 0L);
            Map<String, Object> common = session.finish(base, 1, result, matched);
            Completed completed = fixture.completedPayments(merchantId);
            long ownerBalance = fixture.accountBalance(ownerId);
            boolean closed = "CLOSED".equals(fixture.merchantStatus(merchantId));
            boolean lateRow =
                fixture.settlements(date.plusDays(1)).stream()
                    .anyMatch(row -> row.merchantId() == merchantId);
            boolean ok =
                matched == 1
                    && closed
                    && "REJECTED:MER-003".equals(observed.get("lateStatus"))
                    && completed.total() == EARLY_SALES
                    && ownerBalance == EARLY_SALES
                    && ((List<?>) observed.get("notMatchedAtClosureDate")).isEmpty()
                    && ((List<?>) observed.get("notMatchedNextDay")).isEmpty();
            Map<String, Object> checks =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "lateStatus", observed.get("lateStatus"),
                        "closedAfterSettlement", closed,
                        "completedPayments", completed.count(),
                        "completedTotal", completed.total(),
                        "ownerBalance", ownerBalance,
                        "unclearedAmount", completed.total() - ownerBalance,
                        "lateDailyRowCreated", lateRow,
                        "notMatchedAtClosureDate", observed.get("notMatchedAtClosureDate"),
                        "notMatchedNextDay", observed.get("notMatchedNextDay")));
            checks.putAll(common);
            return checks;
          } finally {
            fixture.undoClosure(merchantId);
          }
        });
  }

  private Round midnightManyRound(PerfObserver observer, String base, int n) {
    LocalDate date = fixture.startDay();
    Long ownerId = fixture.newOwnerId();
    fixture.openAccount(ownerId);
    Long merchantId = fixture.newMerchant(ownerId, 1);

    fixture.at(date.atTime(23, 58));
    List<PayTicket> tickets = new ArrayList<>();
    for (int i = 0; i < n * 2; i++) {
      tickets.add(fixture.ticket(merchantId, LATE_PAYMENT));
    }
    fixture.at(date.atTime(23, 59));
    List<Long> claimed = new ArrayList<>();
    for (PayTicket ticket : tickets) {
      claimed.add(
          idempotencyService
              .claim(UUID.randomUUID().toString(), fixture.request(ticket))
              .paymentId());
    }
    closureService.request(merchantId);

    // 앞의 n건은 자정 전에 완료한다(대조군)
    long beforeMidnightCompleted =
        claimed.subList(0, n).stream().filter(id -> "COMPLETED".equals(complete(id))).count();
    fixture.at(date.plusDays(1).atTime(0, 0, 30));

    List<Task> tasks = new ArrayList<>();
    for (Long paymentId : claimed.subList(n, n * 2)) {
      tasks.add(Task.of("late", () -> complete(paymentId)));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          try {
            Map<String, Long> late = result.counts("late");
            long lateCompleted = late.getOrDefault("COMPLETED", 0L);
            long lateRejected = late.getOrDefault("REJECTED", 0L);
            Map<String, Object> common = session.finish(base, n, result, lateCompleted + lateRejected);

            fixture.moveToNextDay(date);
            dailyService.settle(date);
            closureSettlementService.run();
            List<String> atClosureDate = notMatched(reconciliationService.run(date));
            fixture.moveToNextDay(date.plusDays(1));
            dailyService.settle(date.plusDays(1));
            List<String> nextDay = notMatched(reconciliationService.run(date.plusDays(1)));

            Completed completed = fixture.completedPayments(merchantId);
            long ownerBalance = fixture.accountBalance(ownerId);
            long uncleared = completed.total() - ownerBalance;
            boolean ok =
                beforeMidnightCompleted == n
                    && lateCompleted + lateRejected == n
                    && uncleared == 0
                    && atClosureDate.isEmpty()
                    && nextDay.isEmpty();
            Map<String, Object> checks =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "beforeMidnightCompleted", beforeMidnightCompleted,
                        "lateAttempts", n,
                        "lateCompleted", lateCompleted,
                        "lateRejected", lateRejected,
                        "completedTotal", completed.total(),
                        "ownerBalance", ownerBalance,
                        "unclearedAmount", uncleared,
                        "notMatchedAtClosureDate", atClosureDate,
                        "notMatchedNextDay", nextDay));
            checks.putAll(common);
            return checks;
          } finally {
            fixture.undoClosure(merchantId);
          }
        });
  }

  // 실제 흐름(PaymentFacade)처럼 거절되면 실패를 기록한다
  private String complete(Long paymentId) {
    try {
      return txService.tx(paymentId).status().name();
    } catch (BusinessException e) {
      failureService.failure(paymentId, e.getErrorCode().getCode());
      return "REJECTED";
    }
  }

  private Round closurePayoutRound(PerfObserver observer, String base, int n) {
    MonthPlan plan = fixture.prepareMonth(1);
    Map.Entry<Long, Payee> only = plan.payees().entrySet().iterator().next();
    Long merchantId = only.getKey();
    Payee payee = only.getValue();
    monthlyService.createMissing(plan.month());
    fixture.pay(merchantId, CLOSURE_MONTH_SALES);
    closureService.request(merchantId);
    LocalDate firstDay = plan.month().plusMonths(1).atDay(1);
    fixture.moveToNextDay(firstDay);
    dailyService.settle(firstDay);

    List<Task> tasks = new ArrayList<>();
    tasks.add(
        Task.of(
            "close",
            () -> {
              closureSettlementService.run();
              return ConcurrentRunner.OK;
            }));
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
          try {
            long closeCalls = result.counts("close").getOrDefault(ConcurrentRunner.OK, 0L);
            long payCalls = result.counts("pay").getOrDefault(ConcurrentRunner.OK, 0L);
            Map<String, Object> common = session.finish(base, n, result, closeCalls + payCalls);
            List<MonthlyRow> rows =
                fixture.monthlySettlements(plan.month()).stream()
                    .filter(row -> row.merchantId() == merchantId)
                    .toList();
            List<MonthlyRow> nextRows =
                fixture.monthlySettlements(plan.month().plusMonths(1)).stream()
                    .filter(row -> row.merchantId() == merchantId)
                    .toList();
            boolean allPaid =
                rows.size() == 1
                    && nextRows.size() == 1
                    && MonthlySettlementStatus.PAID.name().equals(rows.get(0).status())
                    && MonthlySettlementStatus.PAID.name().equals(nextRows.get(0).status());
            long expectedTotal = payee.payout() + CLOSURE_MONTH_SALES;
            boolean paidOnce =
                fixture.accountBalance(payee.ownerId()) == expectedTotal
                    && fixture.payoutLines(payee.ownerId()) == 2;
            boolean closed = "CLOSED".equals(fixture.merchantStatus(merchantId));
            List<String> notMatched = notMatched(reconciliationService.run(firstDay));
            boolean ok =
                closeCalls == 1
                    && payCalls == n
                    && allPaid
                    && paidOnce
                    && closed
                    && notMatched.isEmpty();
            Map<String, Object> checks =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "allPaid", allPaid,
                        "paidOnce", paidOnce,
                        "closedAfterSettlement", closed,
                        "expectedTotal", expectedTotal,
                        "reconciliationNotMatched", notMatched));
            checks.putAll(common);
            return checks;
          } finally {
            fixture.undoClosure(merchantId);
          }
        });
  }

  private Round resumeRound(PerfObserver observer, String base, int n) {
    LocalDate date = fixture.startDay();
    Map<Long, Expected> expected = new LinkedHashMap<>();
    for (int m = 1; m <= MERCHANTS; m++) {
      Long merchantId = fixture.newMerchant(null, m);
      long amount = 10_000L * m;
      fixture.pay(merchantId, amount);
      expected.put(merchantId, new Expected(amount, 0));
    }
    fixture.moveToNextDay(date);

    int interrupted = 2;
    int index = 0;
    for (Map.Entry<Long, Expected> e : expected.entrySet()) {
      if (index++ < interrupted) {
        dailyProcessor.settleOne(e.getKey(), date, e.getValue().paymentTotal(), 0);
      }
    }

    AtomicLong created = new AtomicLong();
    AtomicLong skipped = new AtomicLong();
    AtomicLong failed = new AtomicLong();
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tasks.add(
          Task.of(
              "settle",
              () -> {
                SettlementRunResult r = dailyService.settle(date);
                created.addAndGet(r.created());
                skipped.addAndGet(r.skipped());
                failed.addAndGet(r.failed());
                return r.failed() == 0 ? ConcurrentRunner.OK : "FAILED";
              }));
    }
    Plan plan = new Plan(date, expected);

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long matched = result.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L);
          Map<String, Object> common = session.finish(base, n, result, matched);
          List<Row> rows = fixture.settlements(date);
          boolean amountsMatch = plan.matches(rows);
          List<String> notMatched = notMatched(reconciliationService.run(date));
          boolean ok =
              amountsMatch
                  && created.get() == MERCHANTS - interrupted
                  && created.get() + skipped.get() == (long) n * MERCHANTS
                  && failed.get() == 0
                  && matched == n
                  && notMatched.isEmpty();
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "settlementRows", rows.size(),
                      "amountsMatch", amountsMatch,
                      "created", created.get(),
                      "expectedCreated", MERCHANTS - interrupted,
                      "skipped", skipped.get(),
                      "failed", failed.get(),
                      "reconciliationNotMatched", notMatched));
          checks.putAll(common);
          return checks;
        });
  }

  private static List<String> notMatched(List<ReconciliationResult> reconciliation) {
    List<String> notMatched =
        new ArrayList<>(
            reconciliation.stream()
                .filter(r -> r.getStatus() != ReconciliationStatus.MATCHED)
                .map(r -> r.getType() + ":" + r.getStatus())
                .toList());
    if (reconciliation.size() != ReconciliationType.values().length) {
      notMatched.add("TYPES:" + reconciliation.size());
    }
    return notMatched;
  }
}
