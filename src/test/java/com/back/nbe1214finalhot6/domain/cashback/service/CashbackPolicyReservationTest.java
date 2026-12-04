package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.NoticeResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.PolicyHistoryResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.PolicyResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateNoticeRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReductionRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReservationResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackPolicy;
import com.back.nbe1214finalhot6.domain.cashback.entity.PolicyHistoryAction;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 인하 공지 작성과 예약한 인하의 수정. 테스트 시계는 2026-11-18 09:00 KST, 11월 기본 요율은 5% 다. */
@IntegrationTest
@Transactional
class CashbackPolicyReservationTest {

  private static final long OPERATOR_ID = 99L;
  private static final LocalDateTime NOV_20 = LocalDateTime.of(2026, 11, 20, 0, 0);
  private static final LocalDateTime NOV_25 = LocalDateTime.of(2026, 11, 25, 0, 0);
  private static final LocalDateTime DEC_1 = LocalDateTime.of(2026, 12, 1, 0, 0);

  @Autowired private CashbackPolicyService policyService;
  @Autowired private CashbackBudgetService budgetService;
  @Autowired private CashbackNoticeService noticeService;
  @Autowired private CashbackPolicyRepository policyRepository;
  @Autowired private MutableClock clock;
  @Autowired private JdbcTemplate jdbcTemplate;
  @PersistenceContext private EntityManager entityManager;

  @BeforeEach
  void setUp() {
    budgetService.putAnnual(2026, new AnnualBudgetRequest(12_000_000L));
    budgetService.putMonthly(2026, 11, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.05")));
  }

  private static RateNoticeRequest notice(String title, LocalDate homeUntil) {
    return new RateNoticeRequest(title, "본문", true, homeUntil);
  }

  private static RateReductionRequest request(
      String rate, LocalDateTime at, String reason, RateNoticeRequest notice) {
    return new RateReductionRequest(new BigDecimal(rate), at, reason, notice);
  }

  private PolicyResponse reserve() {
    return policyService.reduceRate(
        request("0.03", NOV_20, "첫 사유", notice("첫 공지", LocalDate.of(2026, 11, 25))),
        OPERATOR_ID);
  }

  private NoticeResponse onlyNotice() {
    assertThat(noticeService.list(null, 0, 20).content()).hasSize(1);
    return noticeService.list(null, 0, 20).content().get(0);
  }

  // 목적: 인하할 때 운영자가 쓴 문구와 홈 노출로 공지가 게시되고 수정 표시는 없는지 확인한다.
  @Test
  @DisplayName("인하하면 작성한 공지가 게시된다")
  void reduceWithNotice() {
    PolicyResponse reserved = reserve();

    NoticeResponse published = onlyNotice();
    assertThat(published.title()).isEqualTo("첫 공지");
    assertThat(published.content()).isEqualTo("본문");
    assertThat(published.updatedAt()).isNull();
    assertThat(policyService.getReservation(reserved.policyId()))
        .extracting(RateReservationResponse::reason, r -> r.notice().homeUntil())
        .containsExactly("첫 사유", LocalDate.of(2026, 11, 25));
  }

  // 목적: 홈 종료일이 적용일보다 이르면 인하까지 거절되는지 확인한다.
  @Test
  @DisplayName("홈 종료일이 적용일보다 이르면 인하하지 않는다")
  void reduceRejectsEarlyHomeUntil() {
    assertError(
        () ->
            policyService.reduceRate(
                request("0.03", NOV_20, "사유", notice("공지", LocalDate.of(2026, 11, 19))),
                OPERATOR_ID),
        CashbackErrorCode.INVALID_NOTICE);
  }

  // 목적: 요율, 적용 시각, 사유, 공지가 바뀌고 새 이력에 사유와 근거가 남으며 첫 이력은 그대로인지 확인한다. 월 1회 제한에 걸리지 않아야 한다.
  @Test
  @DisplayName("예약을 수정하면 값과 공지가 바뀌고 새 이력이 남는다")
  void revise() {
    Long id = reserve().policyId();

    PolicyResponse revised =
        policyService.reviseReduction(
            id,
            request("0.04", NOV_25, "고친 사유", notice("고친 공지", LocalDate.of(2026, 11, 30))),
            OPERATOR_ID);

    assertThat(revised.rate()).isEqualByComparingTo("0.04");
    assertThat(revised.startsAt()).isEqualTo(NOV_25);
    assertThat(revised.endsAt()).isEqualTo(DEC_1);
    assertThat(policyRepository.count()).isEqualTo(1);
    NoticeResponse published = onlyNotice();
    assertThat(published.title()).isEqualTo("고친 공지");
    assertThat(published.effectiveFrom()).isEqualTo(NOV_25.toLocalDate());
    assertThat(published.rate()).isEqualByComparingTo("0.04");
    assertThat(published.updatedAt()).isNotNull();
    assertThat(policyService.findHistory(id, 0, 20).content())
        .extracting(
            PolicyHistoryResponse::action,
            PolicyHistoryResponse::reason,
            PolicyHistoryResponse::changedBy,
            h -> h.basis().previousRate().stripTrailingZeros().toPlainString())
        .containsExactly(
            tuple(PolicyHistoryAction.UPDATE, "고친 사유", OPERATOR_ID, "0.05"),
            tuple(PolicyHistoryAction.CREATE, "첫 사유", OPERATOR_ID, "0.05"));
  }

  // 목적: 앞 구간에 이어 시작하는 예약의 시각을 옮기면 앞 구간의 종료도 따라가고, 요율은 앞 구간보다 낮아야 하는지 확인한다.
  @Test
  @DisplayName("시각을 옮기면 앞 구간의 종료도 옮기고 앞 요율보다 낮아야 한다")
  void reviseMovesPrecedingEnd() {
    CashbackPolicy preceding =
        policyRepository.save(
            CashbackPolicy.create(
                new BigDecimal("0.04"),
                LocalDateTime.of(2026, 10, 31, 0, 0),
                DEC_1,
                LocalDateTime.of(2026, 10, 30, 9, 0)));
    Long id = reserve().policyId();

    assertError(
        () -> policyService.reviseReduction(id, request("0.04", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    policyService.reviseReduction(id, request("0.02", NOV_25, "사유", null), OPERATOR_ID);

    assertThat(preceding.getEndsAt()).isEqualTo(NOV_25);
    assertThat(policyService.effectiveRate(NOV_20)).contains(new BigDecimal("0.0400"));
    assertThat(policyService.effectiveRate(NOV_25)).contains(new BigDecimal("0.0200"));
  }

  // 목적: 다른 달로 옮기기, 지난 시각, 기본 요율 이상은 거절하고 값이 그대로인지 확인한다.
  @Test
  @DisplayName("다른 달, 지난 시각, 높은 요율로는 수정할 수 없다")
  void reviseRejectsInvalid() {
    Long id = reserve().policyId();

    assertError(
        () -> policyService.reviseReduction(id, request("0.02", DEC_1, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    assertError(
        () ->
            policyService.reviseReduction(
                id, request("0.02", LocalDateTime.of(2026, 11, 18, 8, 0), "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    assertError(
        () -> policyService.reviseReduction(id, request("0.05", NOV_20, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    assertThat(policyService.get(id).rate()).isEqualByComparingTo("0.03");
  }

  // 목적: 적용이 시작된 구간은 조회도 수정도 CSH-017 이고, 없는 구간은 CSH-001 인지 확인한다.
  @Test
  @DisplayName("적용이 시작되면 수정할 수 없다")
  void reviseAfterStart() {
    Long id = reserve().policyId();
    clock.advance(Duration.ofDays(2));

    assertError(() -> policyService.getReservation(id), CashbackErrorCode.POLICY_ALREADY_APPLIED);
    assertError(
        () -> policyService.reviseReduction(id, request("0.02", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.POLICY_ALREADY_APPLIED);
    assertError(() -> policyService.getReservation(-1L), CashbackErrorCode.POLICY_NOT_FOUND);
  }

  private static void assertError(Runnable action, ErrorCode expected) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).getErrorCode())
        .isEqualTo(expected);
  }

  private CashbackPolicy save(String rate, LocalDateTime start, LocalDateTime end) {
    return policyRepository.save(
        CashbackPolicy.create(new BigDecimal(rate), start, end, LocalDateTime.of(2026, 11, 1, 9, 0)));
  }

  // 목적: 적용 시각이 없는 인하와 없는 구간·월 예산이 없는 달의 수정이 각각 거절되는지 확인한다.
  @Test
  @DisplayName("적용 시각이 없거나 대상 구간·월 예산이 없으면 거절한다")
  void rejectsMissingTargets() {
    assertError(
        () -> policyService.reduceRate(request("0.03", null, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    assertError(
        () -> policyService.reviseReduction(-1L, request("0.02", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.POLICY_NOT_FOUND);
    CashbackPolicy december = save("0.03", LocalDateTime.of(2026, 12, 10, 0, 0), null);
    assertError(
        () ->
            policyService.reviseReduction(
                december.getId(), request("0.02", LocalDateTime.of(2026, 12, 12, 0, 0), "사유", null), OPERATOR_ID),
        CashbackErrorCode.BUDGET_NOT_FOUND);
  }

  // 목적: 수정할 적용 시각이 없거나, 지금 이전이거나(예고 일수가 0 인 설정에서 지금과 같은 시각), 월초에 시작하는 예약은 앞 구간 없이 수정되는지 확인한다.
  @Test
  @DisplayName("적용 시각 검증과 월초 예약의 수정")
  void reviseStartValidationAndMonthStart() {
    Long id = reserve().policyId();
    assertError(
        () -> policyService.reviseReduction(id, request("0.02", null, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
    assertError(
        () ->
            policyService.reviseReduction(
                id, request("0.02", LocalDateTime.of(2026, 11, 18, 9, 0), "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);

    budgetService.putMonthly(2026, 12, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.05")));
    CashbackPolicy december = save("0.03", DEC_1, null);
    policyService.reviseReduction(
        december.getId(),
        request("0.02", LocalDateTime.of(2026, 12, 5, 0, 0), "사유", null),
        OPERATOR_ID);

    assertThat(december.getStartsAt()).isEqualTo(LocalDateTime.of(2026, 12, 5, 0, 0));
  }

  // 목적: 옮기려는 구간이 다른 구간과 겹치면 끝이 정해진 구간과 끝이 없는 구간 모두 거절하는지 확인한다.
  @Test
  @DisplayName("다른 구간과 겹치면 수정할 수 없다")
  void reviseRejectsOverlap() {
    Long id = reserve().policyId(); // 11/20 ~ 12/1
    save("0.04", LocalDateTime.of(2026, 11, 26, 0, 0), LocalDateTime.of(2026, 11, 28, 0, 0));

    assertError(
        () -> policyService.reviseReduction(id, request("0.02", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.POLICY_PERIOD_OVERLAP);
  }

  @Test
  @DisplayName("끝이 없는 구간끼리도 겹치면 수정할 수 없다")
  void reviseRejectsOverlapOpenEnded() {
    CashbackPolicy target = save("0.03", NOV_20, null);
    save("0.04", LocalDateTime.of(2026, 11, 26, 0, 0), null);

    assertError(
        () ->
            policyService.reviseReduction(
                target.getId(), request("0.02", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.POLICY_PERIOD_OVERLAP);
  }

  // 목적: 다음에 예약한 구간보다 요율이 낮거나 같게는 고칠 수 없는지 확인한다.
  @Test
  @DisplayName("다음 예약의 요율보다 높아야 한다")
  void reviseRejectsNotAboveFollowing() {
    CashbackPolicy target = save("0.04", NOV_20, NOV_25);
    save("0.03", NOV_25, DEC_1);

    assertError(
        () ->
            policyService.reviseReduction(
                target.getId(), request("0.03", LocalDateTime.of(2026, 11, 21, 0, 0), "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
  }

  // 목적: 앞 구간의 끝과 같은 시각에 시작하는 예약의 요율만 고치면 앞 구간의 종료를 건드리지 않는지 확인한다.
  @Test
  @DisplayName("시각을 바꾸지 않고 요율만 고치면 앞 구간의 종료는 그대로다")
  void reviseRateOnly_keepsPrecedingEnd() {
    CashbackPolicy preceding =
        policyRepository.save(
            CashbackPolicy.create(
                new BigDecimal("0.04"),
                LocalDateTime.of(2026, 10, 31, 0, 0),
                NOV_20,
                LocalDateTime.of(2026, 10, 30, 9, 0)));
    Long id = reserve().policyId();

    policyService.reviseReduction(id, request("0.02", NOV_20, "사유", null), OPERATOR_ID);

    assertThat(preceding.getEndsAt()).isEqualTo(NOV_20);
    assertThat(policyService.get(id).rate()).isEqualByComparingTo("0.02");
  }

  // 목적: 다음에 예약한 구간보다 높은 요율로는 고칠 수 있는지 확인한다(거절은 낮거나 같을 때뿐).
  @Test
  @DisplayName("다음 예약의 요율보다 높으면 고칠 수 있다")
  void reviseAboveFollowing_ok() {
    CashbackPolicy target = save("0.04", NOV_20, NOV_25);
    save("0.03", NOV_25, DEC_1);

    policyService.reviseReduction(
        target.getId(), request("0.035", LocalDateTime.of(2026, 11, 21, 0, 0), "사유", null), OPERATOR_ID);

    assertThat(policyService.get(target.getId()).rate()).isEqualByComparingTo("0.035");
  }

  // 목적: 기본 요율이 비어 있는 예전 월 예산의 예약을 수정하면 500 오류가 아니라 요율 오류(CSH-003)로 거절하는지 확인한다.
  @Test
  @DisplayName("기본 요율이 없는 예전 월 예산의 예약 수정은 CSH-003 이다")
  void reviseLegacyBudgetWithoutBaseRate() {
    Long id = reserve().policyId();
    jdbcTemplate.update("update cashback_monthly_budget set base_rate = null where budget_month = 11");
    entityManager.clear();

    assertError(
        () -> policyService.reviseReduction(id, request("0.02", NOV_25, "사유", null), OPERATOR_ID),
        CashbackErrorCode.INVALID_POLICY);
  }
}
