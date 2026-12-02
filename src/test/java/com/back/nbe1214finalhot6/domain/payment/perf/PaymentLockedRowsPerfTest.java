package com.back.nbe1214finalhot6.domain.payment.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.stmt.LockedRowCounter;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * C1-pay-locked-rows. 결제 1건(적립 대상)이 트랜잭션마다 커밋 직전에 잡고 있는 행 수.
 *
 * <p>문장 계측(datasource-proxy)이 커밋 직전에 같은 연결로 {@code pageinspect} 를 읽어 센다({@link LockedRowCounter}). 테이블 전체를 읽으므로
 * 요청 1건으로만 한다. 문장 계측을 이 클래스에서 직접 켠다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(properties = "perf.proxy=true")
class PaymentLockedRowsPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
  private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
  @Autowired JdbcTemplate jdbc;
  @Autowired java.time.Clock clock;

  @Test
  @DisplayName("C1-pay-locked-rows 결제 1건이 트랜잭션마다 잡는 행: 결제·QR·지갑·월 한도·연 예산·월 예산 각 1행")
  void 결제가_잠그는_행() throws IOException {
    fixture.ensureBudget();
    jdbc.execute("create extension if not exists pageinspect");
    Long walletId = fixture.wallet(AMOUNT);
    PaymentRequest request = fixture.payRequest(walletId, fixture.qr(fixture.merchant(), AMOUNT));
    // 이 지갑의 월 한도 행이 이미 있는 상태에서 센다(처음이면 행을 새로 만들고 곧 고쳐 두 번 세어진다)
    jdbc.update(
        "insert into cashback_monthly_limit (wallet_id, limit_month, used_amount) values (?, ?, 0) on conflict do nothing",
        walletId,
        java.time.YearMonth.now(clock).atDay(1));

    LockedRowCounter.enable();
    try {
      assertThat(paymentFacade.pay(PerfFixture.newKey(), request).status()).isEqualTo(PaymentStatus.COMPLETED);
      List<Map<String, Object>> transactions = new ArrayList<>();
      for (LockedRowCounter.Result result : LockedRowCounter.results()) {
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("lockOrder", String.join(" > ", result.lockedRows().keySet()));
        tx.put("lockedRows", result.lockedRows());
        transactions.add(tx);
      }

      Map<String, Object> doc = new LinkedHashMap<>();
      doc.put("scenario", "C1-pay-locked-rows");
      doc.put("tool", "pageinspect");
      doc.put("commit", System.getProperty("perf.commit", "unknown"));
      doc.put("executedAt", LocalDateTime.now().toString());
      doc.put("transactions", transactions);
      doc.put("note", "결제 1건(적립 대상)의 트랜잭션별로 커밋 직전에 잡고 있는 기존 행 수. 이 트랜잭션이 새로 만든 버전은 세지 않는다");
      Path file =
          Path.of(System.getProperty("perf.outputDir", "build/perf-results"))
              .resolve("cashback/C1")
              .resolve("C1-pay-locked-rows")
              .resolve(FILE_TIME.format(LocalDateTime.now()) + "-rows.json");
      Files.createDirectories(file.getParent());
      Files.writeString(file, MAPPER.writeValueAsString(doc) + "\n", StandardCharsets.UTF_8);
      System.out.println("[perf] C1-pay-locked-rows " + transactions);

      Map<String, Object> main =
          transactions.stream()
              .filter(t -> String.valueOf(t.get("lockOrder")).contains("cashback_annual_budget"))
              .findFirst()
              .orElseThrow();
      @SuppressWarnings("unchecked")
      Map<String, Long> rows = (Map<String, Long>) main.get("lockedRows");
      assertThat(rows)
          .containsEntry("payment", 1L)
          .containsEntry("qr_code", 1L)
          .containsEntry("wallet", 1L)
          .containsEntry("cashback_monthly_limit", 1L)
          .containsEntry("cashback_annual_budget", 1L)
          .containsEntry("cashback_monthly_budget", 1L);
    } finally {
      LockedRowCounter.disable();
    }
  }
}
