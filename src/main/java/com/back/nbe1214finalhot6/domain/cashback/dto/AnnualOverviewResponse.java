package com.back.nbe1214finalhot6.domain.cashback.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 한 해의 월별 예산 집행.
 *
 * @param dailyDemand 예상 소모에 쓴 하루 예상 수요(소진 예측의 중앙)
 * @param referenceRate 그 수요의 기준으로 본 지금 적용 중인 요율. 없으면 null 이고 요율 보정을 하지 않는다
 * @param months 1월부터 12월까지
 */
public record AnnualOverviewResponse(
    int year,
    BigDecimal dailyDemand,
    BigDecimal referenceRate,
    List<AnnualOverviewMonth> months) {}
