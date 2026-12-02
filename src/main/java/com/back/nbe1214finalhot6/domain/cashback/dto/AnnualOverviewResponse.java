package com.back.nbe1214finalhot6.domain.cashback.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/** 한 해의 월별 예산 집행. */
public record AnnualOverviewResponse(
    int year,
    @Schema(description = "다음 달부터의 예상 소모를 계산했는지. AVAILABLE 이 아니면 그 달들의 예상이 null 이고 부족이 0 이다. 이번 달은 월 예산이 있으면 항상 계산한다")
        ForecastStatus forecastStatus,
    @Schema(description = "기준 달(yyyy-MM). 직전에 끝난 달") String baseMonth,
    @Schema(description = "기준 달의 소모(집행 + 확보, 원). 예산이 없으면 0") long baseAmount,
    @Schema(description = "기준 달의 평균 적용 요율(날짜 비중, 달 중 인하 포함). 월 기본 요율이 없으면 null 이고 요율 보정을 하지 않는다") BigDecimal baseRate,
    @Schema(description = "1월부터 12월까지") List<AnnualOverviewMonth> months) {

  public enum ForecastStatus {
    AVAILABLE,
    /** 직전에 끝난 달의 소모가 없다. */
    NO_BASE_SPEND,
    /** 달 흐름 비율을 만들 수 있는 지난 해 자료가 없다. */
    NO_RATIO
  }
}
