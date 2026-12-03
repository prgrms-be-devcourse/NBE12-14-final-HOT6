package com.back.nbe1214finalhot6.domain.payment.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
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
 * P5 락 보유 시간 증가: 누군가 지갑 행 락을 오래 쥐면 같은 지갑의 결제는 얼마나 기다리나.
 *
 * <p>같은 테스트를 두 가지 설정으로 돌려 개선 전/후를 비교한다. 설정은 {@code payment.lock-timeout-ms}(기본 2000)와
 * {@code payment.tx-timeout-seconds}(기본 3)이고, {@code -PperfLockTimeoutMs=0 -PperfTxTimeoutSeconds=-1} 로 끄면 개선 전과 같다.
 *
 * <ul>
 *   <li>상한 없음(개선 전): 결제의 응답 시간은 "락을 쥔 시간"을 그대로 따라간다. 1초, 5초, 30초로 보여 준다
 *   <li>상한 있음(개선 후, 2초): 락 보유가 상한보다 짧으면(1초) 기다린 뒤 모두 완료, 길면(5초, 30초) 모두 상한 근처에서 PAY-005 로 끝나고 돈은
 *       그대로다
 * </ul>
 */
@Tag("perf")
@IntegrationTest
@Import(PerfFixture.class)
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=10")
class PaymentLockWaitPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final int PAYMENTS = 5;
  private static final long PAY_START_DELAY_MS = 200; // 락을 쥔 쪽이 먼저 잠그도록 결제는 조금 늦게 출발한다

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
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
    fixture.completedPayment(AMOUNT); // 커넥션 생성·첫 실행 비용을 측정 밖에서 치른다
    env = PerfReport.environment(dataSource);
  }

  /** 이 락 보유 시간에서 락 대기 상한에 걸려야 하는가(결제가 락을 기다리기 시작한 뒤에도 상한보다 오래 락이 잡혀 있는가). */
  private boolean capped(long hold) {
    return lockTimeoutMs > 0 && hold - PAY_START_DELAY_MS > lockTimeoutMs;
  }

  private String focus(long hold) {
    if (capped(hold)) {
      return "중점: 락 대기 상한("
          + lockTimeoutMs
          + "ms)이 있어 락을 오래 쥐어도 결제가 상한 근처에서 PAY-005 로 끝나고 돈은 그대로인가(개선 후).";
    }
    if (lockTimeoutMs > 0) {
      return "중점: 락 보유가 상한(" + lockTimeoutMs + "ms)보다 짧아 결제가 기다린 뒤 모두 완료되는가(상한 영향 없음 확인).";
    }
    return "중점: 락 대기 상한이 없어 결제 응답이 락 보유 시간을 그대로 따라가는가(타임아웃 없음 기준값).";
  }

  @Test
  @DisplayName("P5 지갑 락을 1·5·30초 쥐면 같은 지갑 결제는 락 대기 상한까지만 기다린다 (상한이 없으면 그만큼)")
  void P5_락_보유() {
    // 결과는 docs/perf/data/payment/ 아래에 쌓는다(perfTest 의 결과 폴더는 도메인 공통이라 폴더 앞부분을 여기서 붙인다)
    String scenario = "payment/" + PerfRounds.scenarioName("P5-lock-wait");
    List<String> violations = new ArrayList<>();
    long[] holds = {1_000, 5_000, 30_000};
    for (long hold : holds) {
      int rounds = hold >= 30_000 ? 1 : Math.min(PerfRounds.rounds(), 3); // 30초는 1라운드만
      Map<String, Object> conditions = new LinkedHashMap<>();
      conditions.put("holdMillis", hold);
      conditions.put("payments", PAYMENTS);
      conditions.put("payStartDelayMillis", PAY_START_DELAY_MS);
      conditions.put("lockTimeoutMs", lockTimeoutMs);
      conditions.put("txTimeoutSeconds", txTimeoutSeconds);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "hold" + hold / 1000 + "s",
              conditions,
              rounds,
              false,
              Duration.ofMillis(hold + 60_000),
              env,
              new About(
                  "다른 트랜잭션이 지갑 락을 "
                      + hold / 1000
                      + "초 쥐고 있을 때 같은 지갑 결제 "
                      + PAYMENTS
                      + "건이 얼마나 기다리는지 보는 테스트.",
                  focus(hold)),
              () -> prepare(hold)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round prepare(long hold) {
    Long walletId = fixture.wallet(AMOUNT * PAYMENTS);
    Long merchantId = fixture.merchant();
    List<Task> tasks = new ArrayList<>();
    tasks.add(Task.of("holder", () -> fixture.holdWalletLock(walletId, hold)));
    for (int i = 0; i < PAYMENTS; i++) {
      PaymentRequest request = fixture.payRequest(walletId, fixture.qr(merchantId, AMOUNT));
      String key = PerfFixture.newKey();
      tasks.add(
          Task.delayed(
              "pay", PAY_START_DELAY_MS, () -> paymentFacade.pay(key, request).status().name()));
    }
    return Round.of(
        tasks,
        r -> {
          long completed = fixture.payments(walletId, PaymentStatus.COMPLETED);
          long failed = fixture.payments(walletId, PaymentStatus.FAILED);
          long balance = fixture.balance(walletId);
          double minPayMs = r.latency("pay").minMs();
          double maxPayMs = r.latency("pay").maxMs();
          if (capped(hold)) {
            // 개선 후: 전부 락 대기 상한 근처에서 PAY-005 로 끝나고(완료 0), 결제는 FAILED, 돈은 그대로다
            long lockTimeouts =
                r.counts("pay").getOrDefault(PaymentErrorCode.LOCK_TIMEOUT.getCode(), 0L);
            long expectedMaxMs = lockTimeoutMs + 1_000; // 상한 + 락 밖 처리 여유. 락 보유 시간(최대 30초)까지 가면 안 된다
            return PerfRounds.checks(
                completed == 0
                    && failed == PAYMENTS
                    && lockTimeouts == PAYMENTS
                    && balance == AMOUNT * PAYMENTS
                    && maxPayMs <= expectedMaxMs,
                "mode", "capped",
                "completed", completed, "failed", failed, "lockTimeouts", lockTimeouts,
                "balance", balance, "expectedBalance", AMOUNT * PAYMENTS,
                "maxPayMs", maxPayMs, "expectedMaxWaitMs", expectedMaxMs);
          }
          return PerfRounds.checks(
              completed == PAYMENTS && balance == 0,
              "mode", lockTimeoutMs > 0 ? "shorter-than-cap" : "uncapped",
              "completed", completed, "balance", balance,
              // 기대: 가장 빨리 끝난 결제도 (락 보유 - 출발 지연) 이상 기다린다
              "minPayMs", minPayMs, "expectedMinWaitMs", hold - PAY_START_DELAY_MS);
        });
  }
}
