package com.back.nbe1214finalhot6.domain.settlement.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Plan;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Row;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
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
 * S1. 같은 날짜의 일 정산이 동시에 여러 번 실행돼도 가맹점마다 정산이 한 건이고 금액이 맞는가.
 *
 * <p>정산 배치가 겹쳐 돌거나 어드민이 같은 날짜를 다시 실행하는 상황을 흉내 낸다. 막는 장치는 (가맹점, 정산일) 유니크 제약과, 중복 저장을 건너뜀으로 세는 처리다.
 *
 * <ul>
 *   <li>S1-accuracy: 스레드 N개가 같은 날짜를 동시에 정산한다. 가맹점 5곳에 결제 3건과 취소 1건씩이다
 * </ul>
 *
 * <p>불변 조건: 정산 줄 수 = 가맹점 수, 줄마다 매출·취소·확정액이 기대값과 같음, 새로 만든 건 수의 합 = 가맹점 수, 실패 0, 새로 만든 건 + 건너뛴 건 = 호출 수 × 가맹점 수.
 * 진단 실행({@code -PperfProxy=true})과 락 대기 로그 실행({@code -PperfLockLog=true})으로 같은 시나리오를 다시 돌릴 수 있다.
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
class SettlementConcurrencyPerfTest {

  private static final int MERCHANTS = 5;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "settlement/S1";

  @Autowired SettlementPerfFixture fixture;
  @Autowired DailySettlementService settlementService;
  @Autowired DataSource dataSource;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @Test
  @DisplayName("S1-accuracy 같은 날짜 일 정산 동시 실행: 가맹점당 1건, 확정액 = 매출 − 취소")
  void S1_같은_날짜_동시_정산() {
    String base = "S1-accuracy";
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "merchants", MERCHANTS);
      violations.addAll(
          PerfRounds.measure(
              scenario, "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(base, n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round round(String base, int n) {
    Plan plan = fixture.prepareDay(MERCHANTS);
    AtomicLong created = new AtomicLong();
    AtomicLong skipped = new AtomicLong();
    AtomicLong failed = new AtomicLong();

    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tasks.add(
          Task.of(
              "settle",
              () -> {
                SettlementRunResult r = settlementService.settle(plan.date());
                created.addAndGet(r.created());
                skipped.addAndGet(r.skipped());
                failed.addAndGet(r.failed());
                return r.failed() == 0 ? ConcurrentRunner.OK : "FAILED";
              }));
    }

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          List<Row> rows = fixture.settlements(plan.date());
          boolean amountsMatch = plan.matches(rows);
          long matched = result.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L);
          boolean ok =
              amountsMatch
                  && created.get() == MERCHANTS
                  && failed.get() == 0
                  && created.get() + skipped.get() == (long) n * MERCHANTS
                  && matched == n;

          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "settlementRows", rows.size(),
                      "expectedRows", MERCHANTS,
                      "amountsMatch", amountsMatch,
                      "created", created.get(),
                      "skipped", skipped.get(),
                      "failed", failed.get()));
          checks.putAll(session.finish(base, n, result, matched));
          return checks;
        });
  }
}
