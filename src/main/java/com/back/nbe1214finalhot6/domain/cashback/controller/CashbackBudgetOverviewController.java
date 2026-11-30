package com.back.nbe1214finalhot6.domain.cashback.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackAnnualOverviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "캐시백 예산(운영자)", description = "캐시백 연·월 예산 관리 API")
@RestController
@RequestMapping("/api/admin/cashback/budget/annual-overview")
@RequiredArgsConstructor
public class CashbackBudgetOverviewController {

  private final CashbackAnnualOverviewService overviewService;

  @Operation(
      summary = "월별 예산 집행(연간)",
      description =
          "1~12월의 배정·이월·집행·확보와 남은 날의 예상 소모, 부족 예상 금액을 준다. year 를 생략하면 올해다."
              + " 예상 소모는 최근 7일 수요가 그대로 이어진다고 본 값이고, 지난 달에는 없다")
  @GetMapping
  public ApiResponse<AnnualOverviewResponse> overview(@RequestParam(required = false) Integer year) {
    return ApiResponse.ok(overviewService.overview(year));
  }
}
