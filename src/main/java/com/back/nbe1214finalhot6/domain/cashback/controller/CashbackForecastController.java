package com.back.nbe1214finalhot6.domain.cashback.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastAccuracyResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackForecastAccuracyService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackForecastService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackRateSuggestionService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackSameMonthReferenceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "캐시백 소진 예측(운영자)", description = "월 예산의 예상 소진일과 예상 선을 계산하는 API")
@RestController
@RequestMapping("/api/admin/cashback/forecast")
@RequiredArgsConstructor
public class CashbackForecastController {

  private final CashbackForecastService forecastService;
  private final CashbackForecastAccuracyService accuracyService;
  private final CashbackRateSuggestionService suggestionService;
  private final CashbackSameMonthReferenceService sameMonthService;

  @Operation(
      summary = "월 예산 소진 예측",
      description =
          "기준일(오늘)을 뺀 최근 7일의 적립을 현재 요율로 환산한 일평균을 수요로, 날짜별 요율(예약 인하 포함)을 반영해 예상 소진일·대비금 도달일·예상 선을 계산한다."
              + " 읽기만 하며 이번 달만 계산한다. year·month 를 생략하면 이번 달이고, 하나만 주면 400 이다."
              + " 응답에 사용한 가정(수요 기준·배율·범위 폭)과 모델 버전이 함께 나간다")
  @GetMapping
  public ApiResponse<ForecastResponse> forecast(
      @RequestParam(required = false) Integer year, @RequestParam(required = false) Integer month) {
    return ApiResponse.ok(forecastService.forecast(year, month));
  }

  @Operation(
      summary = "소진 예측 오차",
      description =
          "하루 한 번 저장한 예측의 하루 예상 수요(중간)와 그날 실제 적립 확보액(취소 제외)을 비교한다."
              + " 오늘을 뺀 최근 30일 중 예측을 저장한 날만 최근 날짜부터 주고, 차이 크기의 평균과 범위(느림~빠름) 안이었던 날 수를 함께 준다")
  @GetMapping("/accuracy")
  public ApiResponse<ForecastAccuracyResponse> accuracy() {
    return ApiResponse.ok(accuracyService.accuracy());
  }

  @Operation(
      summary = "요율 인하 제안",
      description =
          "이번 달 남은 예산이 월말 전에 대비금에 닿을 것으로 예측되면, 닿지 않게 하는 가장 높은 요율(0.5% 단위, 지금 요율 미만)을 준다."
              + " 제안하지 않으면 status 가 이유다. 읽기만 하며 요율은 바꾸지 않는다. 이번 달 월 예산이 없으면 404(CSH-004)")
  @GetMapping("/rate-suggestion")
  public ApiResponse<RateSuggestionResponse> rateSuggestion() {
    return ApiResponse.ok(suggestionService.suggest());
  }

  @Operation(
      summary = "지난 해 같은 달 지표",
      description =
          "이번 달과 같은 달의 하루 평균 결제금액이 전달보다 얼마나 늘거나 줄었는지를 값이 있는 최근 3개 해의 평균과 해별 값으로 준다."
              + " 넣어 둔 인천e음 자료가 있는 달은 그 값만, 없는 달은 이 서비스의 기록을 쓰며 금액은 주지 않는다."
              + " 참고용이며 소진 예측과 요율 제안에는 쓰지 않는다. 월 예산이 없어도 응답한다")
  @GetMapping("/same-month")
  public ApiResponse<SameMonthReferenceResponse> sameMonth() {
    return ApiResponse.ok(sameMonthService.reference());
  }
}
