package com.back.nbe1214finalhot6.domain.cashback.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

/** 작년 같은 달의 인천e음 보조 지표. 예측 계산에는 쓰지 않는다. */
public record LastYearReferenceResponse(
    @Schema(description = "대상 달(yyyy-MM). 작년 같은 달") String month,
    @Schema(description = "하루 평균 결제금액의 전월 대비 증감률(-0.091 = -9.1%). 두 달 중 하나라도 자료가 없으면 null")
        BigDecimal paymentChangeRate,
    @Schema(description = "당시 요율. 확인하지 못한 달은 null") String rateNote) {}
