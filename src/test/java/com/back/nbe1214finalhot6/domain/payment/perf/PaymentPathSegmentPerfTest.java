package com.back.nbe1214finalhot6.domain.payment.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * C1-pay-path. 결제 전체 경로(서비스 호출)의 구간별 시간과 락 보유 시간을 뽑는다.
 *
 * <p>서로 다른 지갑·QR·가맹점 N개가 동시에 {@code PaymentFacade.pay} 를 부른다(적립 대상). 겹치는 자원은 캐시백 예산 행뿐이라, 결제 트랜잭션 안에서
 * 예산 행이 얼마나 오래 잡히는지(C1 의 {@code reserve} 단독 값과 비교)를 본다. 진단 실행({@code -PperfProxy=true})에서만 구간이 나온다.
 *
 * <p>결제가 트랜잭션을 여러 개로 나눠 쓰면 락 순서별 묶음(경로)이 여러 개로 나뉘어 저장된다. 지연·처리량은 측정 실행(프록시 끔)의 값을 쓴다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      // -PperfLockLog=true 일 때만 측정 연결마다 락 대기 로그를 켠다(아니면 아무 일도 하지 않는 SQL)
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class PaymentPathSegmentPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String SCENARIO = "C1-pay-path";

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, "cashback/C1");
  }

  @Test
  @DisplayName("C1-pay-path 서로 다른 지갑·QR 결제 N건 동시: 결제 경로의 구간·락 보유 시간")
  void 결제_경로() {
    String scenario = observer.scenario(SCENARIO);
    observer.reset();
    List<String> violations = new ArrayList<>();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "amount", AMOUNT);
      violations.addAll(
          PerfRounds.measure(
              scenario, "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round round(int n) {
    List<Long> wallets = new ArrayList<>();
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      Long walletId = fixture.wallet(AMOUNT);
      wallets.add(walletId);
      PaymentRequest request = fixture.payRequest(walletId, fixture.qr(fixture.merchant(), AMOUNT));
      String key = PerfFixture.newKey();
      tasks.add(Task.of("pay", () -> paymentFacade.pay(key, request).status().name()));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long completed = result.counts("pay").getOrDefault(PaymentStatus.COMPLETED.name(), 0L);
          long earnings = 0;
          for (Long walletId : wallets) {
            earnings +=
                jdbc.queryForObject(
                    "select count(*) from cashback_earning where wallet_id = ?", Long.class, walletId);
          }
          boolean ok = completed == n && earnings == n;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(ok, "completed", completed, "earningRows", earnings));
          checks.putAll(session.finish(SCENARIO, n, result, completed));
          return checks;
        });
  }
}
