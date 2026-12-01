package com.back.nbe1214finalhot6.domain.cashback.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackAnnualOverviewService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackMonthRatioService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "캐시백 예산(운영자)", description = "캐시백 연·월 예산 관리 API")
@RestController
@RequestMapping("/api/admin/cashback/budget")
@RequiredArgsConstructor
public class CashbackBudgetOverviewController {

  private final CashbackAnnualOverviewService overviewService;
  private final CashbackMonthRatioService monthRatioService;

  @Operation(
      summary = "월별 예산 집행(연간)",
      description =
          "1~12월의 배정·이월·집행·확보와 앞으로의 예상 소모, 부족 예상 금액을 준다. year 를 생략하면 올해다."
              + " 예상 소모는 직전에 끝난 달의 소모에 달 흐름 비율과 요율 비율을 곱한 달 단위 값이고, 지난 달에는 없다")
  @GetMapping("/annual-overview")
  public ApiResponse<AnnualOverviewResponse> overview(@RequestParam(required = false) Integer year) {
    return ApiResponse.ok(overviewService.overview(year));
  }

  @Operation(
      summary = "월 배정 참고 비율",
      description =
          "year 의 월 배정을 채울 때 참고할 1~12월의 비율을 준다. 그 해보다 앞서고 12달 자료가 모두 있는 최근 3개 해의 결제 흐름이며,"
              + " 넣어 둔 인천e음 자료가 있는 해는 그 자료만, 없는 해는 이 서비스의 기록을 쓴다. 참고용이고 읽기만 한다")
  @GetMapping("/month-ratios")
  public ApiResponse<MonthRatioResponse> monthRatios(@RequestParam int year) {
    return ApiResponse.ok(monthRatioService.ratios(year));
  }
}
