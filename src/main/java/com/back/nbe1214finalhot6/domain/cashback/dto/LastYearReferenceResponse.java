package com.back.nbe1214finalhot6.domain.cashback.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

/** 작년 같은 달의 보조 지표. 하루 평균 결제금액의 전월 대비 증감률(-0.091 = -9.1%)만 준다. 예측 계산에는 쓰지 않는다. */
public record LastYearReferenceResponse(
    @Schema(description = "대상 달(yyyy-MM). 작년 같은 달") String month,
    @Schema(description = "이 서비스의 증감률. 전달 1일부터의 기록이 없거나 두 달 중 하나라도 결제가 없으면 null")
        BigDecimal serviceChangeRate,
    @Schema(description = "인천e음의 증감률. 두 달 중 하나라도 자료가 없으면 null") BigDecimal incheonChangeRate,
    @Schema(description = "인천e음의 당시 요율. 확인하지 못한 달은 null") String incheonRateNote) {}
