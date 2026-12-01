package com.back.nbe1214finalhot6.domain.cashback.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.config.SecurityConfig;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackAnnualOverviewService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackMonthRatioService;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(CashbackBudgetOverviewController.class)
@Import(SecurityConfig.class)
@WithMockUser(roles = "ADMIN")
class CashbackBudgetOverviewControllerTest {

  private static final String URL = "/api/admin/cashback/budget/annual-overview";
  private static final String RATIO_URL = "/api/admin/cashback/budget/month-ratios";

  @Autowired private MockMvc mockMvc;
  @MockitoBean private JwtProvider jwtProvider; // 보안 설정이 토큰 검사에 쓴다
  @MockitoBean private CashbackAnnualOverviewService overviewService;
  @MockitoBean private CashbackMonthRatioService monthRatioService;

  // 목적: 연도를 넘기고, 월별 값이 공통 응답 형식으로 내려가는지 확인한다.
  @Test
  @DisplayName("연간 월별 집행을 반환한다")
  void overview_ok() throws Exception {
    given(overviewService.overview(2026))
        .willReturn(
            new AnnualOverviewResponse(
                2026,
                AnnualOverviewResponse.ForecastStatus.AVAILABLE,
                "2026-10",
                430_000L,
                new BigDecimal("0.1000"),
                List.of(
                    new AnnualOverviewMonth(
                        11, true, 600_000L, 0L, 0L, 0L, 240_000L, 60_000L, new BigDecimal("0.1000"), 360_000L, 60_000L))));

    mockMvc
        .perform(get(URL).param("year", "2026"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.year").value(2026))
        .andExpect(jsonPath("$.data.forecastStatus").value("AVAILABLE"))
        .andExpect(jsonPath("$.data.baseMonth").value("2026-10"))
        .andExpect(jsonPath("$.data.baseAmount").value(430_000))
        .andExpect(jsonPath("$.data.baseRate").value(0.1))
        .andExpect(jsonPath("$.data.months[0].month").value(11))
        .andExpect(jsonPath("$.data.months[0].baseRate").value(0.1))
        .andExpect(jsonPath("$.data.months[0].forecastAmount").value(360_000))
        .andExpect(jsonPath("$.data.months[0].shortageAmount").value(60_000));
  }

  // 목적: 운영자가 아니면 볼 수 없는지 확인한다.
  @Test
  @WithMockUser(roles = "USER")
  @DisplayName("이용자는 볼 수 없다")
  void overview_forbidden() throws Exception {
    mockMvc.perform(get(URL)).andExpect(status().isForbidden());
  }

  // 목적: 달의 비율과 평균에 넣은 해·자료가 내려가는지 확인한다.
  @Test
  @DisplayName("월 배정 참고 비율을 반환한다")
  void monthRatios_ok() throws Exception {
    given(monthRatioService.ratios(2027))
        .willReturn(
            new MonthRatioResponse(
                List.of(new BigDecimal("0.9664")),
                List.of(
                    new MonthRatioResponse.BasisYear(
                        2025, List.of(SameMonthReferenceResponse.Source.INCHEON)))));

    mockMvc
        .perform(get(RATIO_URL).param("year", "2027"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.ratios[0]").value(0.9664))
        .andExpect(jsonPath("$.data.basis[0].year").value(2025))
        .andExpect(jsonPath("$.data.basis[0].sources[0]").value("INCHEON"));
  }

  // 목적: 운영자가 아니면 비율을 볼 수 없는지 확인한다.
  @Test
  @WithMockUser(roles = "USER")
  @DisplayName("이용자는 참고 비율을 볼 수 없다")
  void monthRatios_forbidden() throws Exception {
    mockMvc.perform(get(RATIO_URL).param("year", "2027")).andExpect(status().isForbidden());
  }
}
