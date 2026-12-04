package com.back.nbe1214finalhot6.domain.reconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.reconciliation.dto.ReconciliationResultResponse;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationResult;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationType;
import com.back.nbe1214finalhot6.domain.reconciliation.exception.ReconciliationErrorCode;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.ReconciliationResultRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class ReconciliationQueryServiceTest {

  private static final LocalDate SEP_FIRST = LocalDate.of(2026, 9, 1);
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 0, 50);

  @Autowired ReconciliationQueryService queryService;
  @Autowired ReconciliationResultRepository resultRepository;

  @AfterEach
  void cleanUp() {
    resultRepository.deleteAll();
  }

  @Test
  @DisplayName("기간 안의 대사 결과만 최근 실행 순으로 조회한다")
  void 기간안_결과를_최근실행순으로_조회() {
    save(SEP_FIRST.minusDays(1));
    Long first = save(SEP_FIRST);
    Long second = save(LocalDate.of(2026, 9, 10));
    Long third = save(LocalDate.of(2026, 9, 10));
    save(LocalDate.of(2026, 9, 11));

    List<ReconciliationResultResponse> results =
        queryService.getResults(SEP_FIRST, LocalDate.of(2026, 9, 10));

    assertThat(results)
        .extracting(ReconciliationResultResponse::id)
        .containsExactly(third, second, first);
  }

  @Test
  @DisplayName("시작일이 종료일보다 늦으면 조회할 수 없다")
  void 시작일이_종료일보다_늦으면_거절() {
    assertInvalidPeriod(LocalDate.of(2026, 9, 2), SEP_FIRST);
  }

  @Test
  @DisplayName("시작일과 종료일이 같은 하루 조회는 할 수 있다")
  void 하루_조회가능() {
    Long id = save(SEP_FIRST);

    assertThat(queryService.getResults(SEP_FIRST, SEP_FIRST))
        .extracting(ReconciliationResultResponse::id)
        .containsExactly(id);
  }

  @Test
  @DisplayName("시작일과 종료일을 포함해 31일까지는 조회할 수 있다")
  void 기간_31일까지는_조회가능() {
    Long last = save(LocalDate.of(2026, 10, 1));

    assertThat(queryService.getResults(SEP_FIRST, LocalDate.of(2026, 10, 1)))
        .extracting(ReconciliationResultResponse::id)
        .containsExactly(last);
  }

  @Test
  @DisplayName("32일이 되는 기간은 조회할 수 없다")
  void 기간_32일이면_거절() {
    assertInvalidPeriod(SEP_FIRST, LocalDate.of(2026, 10, 2));
  }

  private void assertInvalidPeriod(LocalDate from, LocalDate to) {
    assertThatThrownBy(() -> queryService.getResults(from, to))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ReconciliationErrorCode.INVALID_PERIOD));
  }

  private Long save(LocalDate targetDate) {
    return resultRepository
        .save(
            ReconciliationResult.of(
                ReconciliationType.DAILY_NET_SALES, targetDate, 1, List.of(), NOW))
        .getId();
  }
}
