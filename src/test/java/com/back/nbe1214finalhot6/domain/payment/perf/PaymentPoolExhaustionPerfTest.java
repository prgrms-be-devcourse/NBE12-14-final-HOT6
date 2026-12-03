package com.back.nbe1214finalhot6.domain.payment.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
import com.back.nbe1214finalhot6.domain.payment.service.MerchantPaymentQueryService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfFixture.CompletedPayment;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.About;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * P6 커넥션 풀 고갈: 락을 기다리는 결제가 커넥션을 붙잡으면, 락과 상관없는 조회까지 느려지나.
 *
 * <p>풀을 2 로 줄여 상황을 작게 재현한다. 지갑 락을 3초 쥔 트랜잭션(커넥션 1개) + 그 지갑으로 결제 3건(락을 기다리며 커넥션을 붙잡음) + 사장님 결제
 * 목록 조회 5건(지갑 락과 무관). 비교를 위해 같은 조회만 돌린 경우(reads-only)도 잰다. 조회가 느려졌다면 락 대기가 풀을 통해 다른 기능으로 번진
 * 것이고, 락 대기 상한·트랜잭션 타임아웃(#263)이 필요한 이유다.
 */
@Tag("perf")
@IntegrationTest
@Import(PerfFixture.class)
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=2")
class PaymentPoolExhaustionPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long HOLD_MS = 3_000;
  private static final int PAYMENTS = 3;
  private static final int READS = 5;

  // 결과 파일 맨 위에 적는 설명
  private static final About READS_ONLY =
      new About(
          "락·결제 없이 사장님 결제 목록 조회 " + READS + "건만 보내는 비교 기준 테스트(커넥션 풀 2개).",
          "중점: 락 대기 상황(hold3s)과 비교할 조회 본래 속도. 이 값이 기준이다.");
  private static final About HOLD_3S =
      new About(
          "커넥션 풀 2개에서 지갑 락을 3초 쥐고 같은 지갑 결제 " + PAYMENTS + "건이 기다릴 때, 락과 무관한 결제 목록 조회 " + READS
              + "건이 얼마나 밀리는지 보는 테스트.",
          "중점: 락 대기가 커넥션 풀로 번져 무관한 조회까지 느려지는가(reads-only 와 비교).");

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
  @Autowired MerchantPaymentQueryService merchantPaymentQueryService;
  @Autowired DataSource dataSource;

  // 결제 T2 의 시간 제한 설정(0 이하/-1 이면 꺼진 개선 전 상태). 결과 파일의 조건에 함께 남긴다
  @Value("${payment.lock-timeout-ms:2000}")
  long lockTimeoutMs;

  @Value("${payment.tx-timeout-seconds:3}")
  int txTimeoutSeconds;

  Environment env;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("P6 풀 2개에서 락 대기 결제가 커넥션을 잡으면 무관한 결제 목록 조회도 밀린다")
  void P6_풀_고갈() {
    // 결과는 docs/perf/data/payment/ 아래에 쌓는다(perfTest 의 결과 폴더는 도메인 공통이라 폴더 앞부분을 여기서 붙인다)
    String scenario = "payment/" + PerfRounds.scenarioName("P6-pool-wait");
    int rounds = Math.min(PerfRounds.rounds(), 3);
    List<String> violations = new ArrayList<>();

    // 비교 기준: 락·결제 없이 조회만
    Map<String, Object> readsOnly = new LinkedHashMap<>();
    readsOnly.put("reads", READS);
    readsOnly.put("lockTimeoutMs", lockTimeoutMs);
    readsOnly.put("txTimeoutSeconds", txTimeoutSeconds);
    violations.addAll(
        PerfRounds.measure(
            scenario, "reads-only", readsOnly, rounds, true,
            Duration.ofSeconds(60), env, READS_ONLY, () -> prepare(false)));

    Map<String, Object> conditions = new LinkedHashMap<>();
    conditions.put("holdMillis", HOLD_MS);
    conditions.put("payments", PAYMENTS);
    conditions.put("reads", READS);
    conditions.put("lockTimeoutMs", lockTimeoutMs);
    conditions.put("txTimeoutSeconds", txTimeoutSeconds);
    violations.addAll(
        PerfRounds.measure(
            scenario, "hold3s", conditions, rounds, false,
            Duration.ofSeconds(90), env, HOLD_3S, () -> prepare(true)));

    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round prepare(boolean withLockHolder) {
    // 조회할 가맹점에 결제 내역 1건을 만들어 둔다
    CompletedPayment existing = fixture.completedPayment(AMOUNT);
    Long merchantId = existing.merchantId();
    Long walletId = fixture.wallet(AMOUNT * PAYMENTS);
    List<Task> tasks = new ArrayList<>();
    if (withLockHolder) {
      tasks.add(Task.of("holder", () -> fixture.holdWalletLock(walletId, HOLD_MS)));
      for (int i = 0; i < PAYMENTS; i++) {
        PaymentRequest request = fixture.payRequest(walletId, fixture.qr(merchantId, AMOUNT));
        String key = PerfFixture.newKey();
        tasks.add(Task.delayed("pay", 200, () -> paymentFacade.pay(key, request).status().name()));
      }
    }
    for (int i = 0; i < READS; i++) {
      tasks.add(
          Task.delayed(
              "read",
              withLockHolder ? 500 : 0,
              () -> {
                merchantPaymentQueryService.get(merchantId, null, null, 0, 20);
                return ConcurrentRunner.OK;
              }));
    }
    return Round.of(
        tasks,
        r -> {
          long readOk = r.counts("read").getOrDefault(ConcurrentRunner.OK, 0L);
          long completed =
              withLockHolder ? fixture.payments(walletId, PaymentStatus.COMPLETED) : PAYMENTS;
          // 시간 제한이 켜져 있으면 락을 오래 기다린 결제는 PAY-005/PAY-004 로 끝날 수 있다(그때도 돈은 그대로여야 한다)
          long timedOut =
              withLockHolder
                  ? r.counts("pay").getOrDefault(PaymentErrorCode.LOCK_TIMEOUT.getCode(), 0L)
                      + r.counts("pay").getOrDefault(PaymentErrorCode.PAYMENT_TIMEOUT.getCode(), 0L)
                  : 0L;
          boolean limited = lockTimeoutMs > 0 || txTimeoutSeconds > 0;
          boolean paymentsOk = limited ? completed + timedOut == PAYMENTS : completed == PAYMENTS;
          long balance = fixture.balance(walletId);
          boolean moneyOk = !withLockHolder || balance == AMOUNT * (PAYMENTS - completed);
          return PerfRounds.checks(
              readOk == READS && paymentsOk && moneyOk,
              "readOk", readOk, "paymentsCompleted", completed, "paymentsTimedOut", timedOut,
              "balance", balance,
              "readP50Ms", r.latency("read").p50Ms(), "readMaxMs", r.latency("read").maxMs());
        });
  }
}
