package com.back.nbe1214finalhot6.domain.cashback.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/** 지난 해들의 이번 달 보조 지표. 하루 평균 결제금액의 전월 대비 증감률만 준다. 예측 계산에는 쓰지 않는다. */
public record SameMonthReferenceResponse(
    @Schema(description = "대상 달(1~12). 이번 달") int month,
    @Schema(description = "최근 3개 해의 평균 증감률(-0.054 = -5.4%). 해마다 값 하나를 쓴다. 자료가 없으면 null")
        BigDecimal changeRate,
    @Schema(description = "평균에 넣은 값. 최근 해부터") List<Observation> history) {

  public record Observation(
      @Schema(description = "비교한 달(yyyy-MM)") String yearMonth,
      @Schema(description = "계산에 쓴 자료") Source source,
      @Schema(description = "그 달의 전월 대비 증감률") BigDecimal changeRate,
      @Schema(description = "당시 요율. 확인하지 못했으면 null") String rateNote) {}

  public enum Source {
    /** 이 서비스의 결제 기록. 인천e음 자료가 없는 달에만 쓴다. */
    SERVICE,
    /** 넣어 둔 인천e음 자료. 있으면 서비스의 결제 기록 대신 쓴다. */
    INCHEON
  }
}
