package com.back.nbe1214finalhot6.domain.settlement.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.config.SecurityConfig;
import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.PageResponse;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementItem;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementItem;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.exception.SettlementErrorCode;
import com.back.nbe1214finalhot6.domain.settlement.service.AdminSettlementQueryService;
import com.back.nbe1214finalhot6.support.WithAuthUser;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SettlementAdminQueryController.class)
@Import({SecurityConfig.class, SettlementAdminQueryControllerTest.FixedClockConfig.class})
@WithAuthUser(role = UserRole.ADMIN)
class SettlementAdminQueryControllerTest {

  // 2026-11-23 09:00 KST. 어제는 11/22, 지난달은 10월이다.
  @TestConfiguration
  static class FixedClockConfig {
    @Bean
    Clock clock() {
      return Clock.fixed(Instant.parse("2026-11-23T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    }
  }

  @Autowired private MockMvc mockMvc;
  @MockitoBean private JwtProvider jwtProvider; // 보안 설정이 토큰 검사에 쓴다
  @MockitoBean private AdminSettlementQueryService queryService;

  private static AdminDailySettlementListResponse dailyResponse(LocalDate date) {
    AdminDailySettlementItem item =
        new AdminDailySettlementItem(7L, "가 가맹점", 30_000L, 5_000L, 25_000L, 0L, 25_000L, 0L);
    return new AdminDailySettlementListResponse(
        date,
        new AdminDailySettlementSummary(1L, 30_000L, 5_000L, 25_000L, 25_000L),
        new PageResponse<>(List.of(item), 0, 20, 1, 1));
  }

  private static AdminMonthlySettlementListResponse monthlyResponse(YearMonth month) {
    AdminMonthlySettlementItem item =
        new AdminMonthlySettlementItem(
            7L,
            "가 가맹점",
            120_000L,
            MonthlySettlementStatus.PAID,
            LocalDateTime.of(2026, 11, 1, 0, 31));
    return new AdminMonthlySettlementListResponse(
        month,
        new AdminMonthlySettlementSummary(1L, 0L, 120_000L, 0L),
        new PageResponse<>(List.of(item), 0, 20, 1, 1));
  }

  @Test
  @DisplayName("날짜를 지정하면 그날의 일 정산 목록과 합계를 반환한다")
  void 일정산_날짜지정() throws Exception {
    LocalDate date = LocalDate.of(2026, 11, 20);
    given(queryService.getDaily(date, 0, 20)).willReturn(dailyResponse(date));

    mockMvc
        .perform(get("/api/admin/settlements/daily").param("date", "2026-11-20"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.date").value("2026-11-20"))
        .andExpect(jsonPath("$.data.summary.merchantCount").value(1))
        .andExpect(jsonPath("$.data.summary.netSales").value(25_000))
        .andExpect(jsonPath("$.data.items.content[0].merchantName").value("가 가맹점"))
        .andExpect(jsonPath("$.data.items.content[0].confirmedAmount").value(25_000))
        .andExpect(jsonPath("$.data.items.totalElements").value(1));
  }

  @Test
  @DisplayName("날짜를 생략하면 어제의 일 정산을 조회한다")
  void 일정산_날짜생략() throws Exception {
    LocalDate yesterday = LocalDate.of(2026, 11, 22);
    given(queryService.getDaily(yesterday, 0, 20)).willReturn(dailyResponse(yesterday));

    mockMvc
        .perform(get("/api/admin/settlements/daily"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.date").value("2026-11-22"));
  }

  @Test
  @DisplayName("페이지와 크기를 넘기면 그대로 서비스에 전달한다")
  void 일정산_페이지전달() throws Exception {
    LocalDate date = LocalDate.of(2026, 11, 20);
    given(queryService.getDaily(date, 2, 5)).willReturn(dailyResponse(date));

    mockMvc
        .perform(
            get("/api/admin/settlements/daily")
                .param("date", "2026-11-20")
                .param("page", "2")
                .param("size", "5"))
        .andExpect(status().isOk());

    verify(queryService).getDaily(date, 2, 5);
  }

  @Test
  @DisplayName("오늘 이후 날짜면 400 STL-001 로 응답한다")
  void 일정산_오늘이후() throws Exception {
    LocalDate today = LocalDate.of(2026, 11, 23);
    given(queryService.getDaily(today, 0, 20))
        .willThrow(new BusinessException(SettlementErrorCode.SETTLEMENT_DATE_NOT_ALLOWED));

    mockMvc
        .perform(get("/api/admin/settlements/daily").param("date", "2026-11-23"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("STL-001"));
  }

  @Test
  @DisplayName("날짜 형식이 올바르지 않으면 400 COM-001 로 응답한다")
  void 일정산_날짜형식오류() throws Exception {
    mockMvc
        .perform(get("/api/admin/settlements/daily").param("date", "2026/11/20"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COM-001"));
  }

  @Test
  @DisplayName("달을 지정하면 그 달의 월 정산 목록과 합계를 반환한다")
  void 월정산_달지정() throws Exception {
    YearMonth month = YearMonth.of(2026, 9);
    given(queryService.getMonthly(month, 0, 20)).willReturn(monthlyResponse(month));

    mockMvc
        .perform(get("/api/admin/settlements/monthly").param("month", "2026-09"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.month").value("2026-09"))
        .andExpect(jsonPath("$.data.summary.paidCount").value(1))
        .andExpect(jsonPath("$.data.summary.paidAmount").value(120_000))
        .andExpect(jsonPath("$.data.items.content[0].status").value("PAID"))
        .andExpect(jsonPath("$.data.items.content[0].merchantName").value("가 가맹점"));
  }

  @Test
  @DisplayName("달을 생략하면 지난달의 월 정산을 조회한다")
  void 월정산_달생략() throws Exception {
    YearMonth lastMonth = YearMonth.of(2026, 10);
    given(queryService.getMonthly(lastMonth, 0, 20)).willReturn(monthlyResponse(lastMonth));

    mockMvc
        .perform(get("/api/admin/settlements/monthly"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.month").value("2026-10"));
  }

  @Test
  @DisplayName("이번 달 이후면 400 STL-003 으로 응답한다")
  void 월정산_이번달이후() throws Exception {
    YearMonth thisMonth = YearMonth.of(2026, 11);
    given(queryService.getMonthly(thisMonth, 0, 20))
        .willThrow(new BusinessException(SettlementErrorCode.SETTLEMENT_MONTH_NOT_ALLOWED));

    mockMvc
        .perform(get("/api/admin/settlements/monthly").param("month", "2026-11"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("STL-003"));
  }

  @Test
  @WithAuthUser(role = UserRole.OWNER)
  @DisplayName("점주가 호출하면 403 이고 조회하지 않는다")
  void 점주_403() throws Exception {
    mockMvc.perform(get("/api/admin/settlements/daily")).andExpect(status().isForbidden());
    mockMvc.perform(get("/api/admin/settlements/monthly")).andExpect(status().isForbidden());

    verify(queryService, never()).getDaily(any(), anyInt(), anyInt());
    verify(queryService, never()).getMonthly(any(), anyInt(), anyInt());
  }

  @Test
  @WithAnonymousUser
  @DisplayName("토큰이 없으면 401 (COM-005)")
  void 토큰없음_401() throws Exception {
    mockMvc
        .perform(get("/api/admin/settlements/daily"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COM-005"));
  }
}
