package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.NoticeResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.NoticeUpdateRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateNoticeRequest;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackPolicy;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 공지 서비스의 입력 검증과 드문 분기. 테스트 시계는 2026-11-18 09:00 KST 다. */
@IntegrationTest
@Transactional
class CashbackNoticeBranchTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

  @Autowired private CashbackNoticeService noticeService;
  @Autowired private CashbackBudgetService budgetService;
  @Autowired private CashbackPolicyRepository policyRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeEach
  void setUpBudget() {
    budgetService.putAnnual(2026, new AnnualBudgetRequest(12_000_000L));
    budgetService.putMonthly(2026, 11, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.03")));
  }

  private long insertPolicy(String rate, LocalDateTime startsAt, LocalDateTime endsAt) {
    return jdbcTemplate.queryForObject(
        "insert into cashback_policy (rate, starts_at, ends_at, created_at) values (?, ?, ?, ?) returning id",
        Long.class,
        new BigDecimal(rate),
        startsAt,
        endsAt,
        startsAt);
  }

  private long insertPastNotice() {
    return jdbcTemplate.queryForObject(
        "insert into cashback_notice (type, content, effective_from, created_at) values (?, ?, ?, ?) returning id",
        Long.class,
        "BUDGET_NOTICE",
        "소진 예고",
        TODAY.minusDays(1),
        LocalDateTime.of(2026, 11, 17, 9, 0));
  }

  private static NoticeUpdateRequest request(String title, String content) {
    return new NoticeUpdateRequest(title, content, false, null);
  }

  private void assertInvalid(NoticeUpdateRequest request) {
    long id = insertPastNotice();
    assertThatThrownBy(() -> noticeService.update(id, request))
        .isInstanceOf(BusinessException.class)
        .extracting(e -> ((BusinessException) e).getErrorCode())
        .isEqualTo(CashbackErrorCode.INVALID_NOTICE);
  }

  // 목적: 제목·본문이 비었거나 길이를 넘으면 수정을 거절하고, 각 조건(null·공백·초과)이 따로 걸리는지 확인한다.
  @Test
  @DisplayName("제목이나 본문이 없거나 길이를 넘으면 수정을 거절한다")
  void update_invalidText() {
    assertInvalid(request(null, "본문"));
    assertInvalid(request(" ", "본문"));
    assertInvalid(request("가".repeat(101), "본문"));
    assertInvalid(request("제목", null));
    assertInvalid(request("제목", " "));
    assertInvalid(request("제목", "가".repeat(501)));
  }

    // 목적: 예약한 정책에 공지가 없으면 개정이 새 공지를 등록하고, 문구를 주면 그 문구가 쓰이는지 확인한다.
  @Test
  @DisplayName("공지가 없는 정책을 개정하면 새 공지를 등록한다")
  void revisePolicyChange_withoutNotice_registers() {
    long id = insertPolicy("0.02", LocalDateTime.of(2026, 11, 20, 12, 0), null);
    CashbackPolicy policy = policyRepository.findById(id).orElseThrow();

    noticeService.revisePolicyChange(
        policy, new RateNoticeRequest("직접 쓴 제목", "직접 쓴 본문", false, null), LocalDateTime.of(2026, 11, 18, 9, 0));

    assertThat(noticeService.list(null, 0, 20).content())
        .singleElement()
        .satisfies(n -> assertThat(n.title()).isEqualTo("직접 쓴 제목"));
  }

  // 목적: 같은 시각에 끝나는 정책이 둘이어도 공지 목록이 중복 키로 실패하지 않는지 확인한다.
  @Test
  @DisplayName("같은 시각에 끝난 정책이 둘이어도 공지 목록이 조회된다")
  void list_duplicateEndsAt() {
    LocalDateTime nov20 = LocalDateTime.of(2026, 11, 20, 12, 0);
    insertPolicy("0.02", LocalDateTime.of(2026, 11, 10, 0, 0), nov20);
    insertPolicy("0.025", LocalDateTime.of(2026, 11, 12, 0, 0), nov20);
    long next = insertPolicy("0.015", nov20, null);
    jdbcTemplate.update(
        "insert into cashback_notice (type, content, effective_from, policy_id, created_at) values (?, ?, ?, ?, ?)",
        "POLICY_CHANGE",
        "예고",
        nov20.toLocalDate(),
        next,
        nov20);

    List<NoticeResponse> notices = noticeService.list(null, 0, 20).content();

    assertThat(notices).singleElement().satisfies(n -> assertThat(n.previousRate()).isNotNull());
  }
}
