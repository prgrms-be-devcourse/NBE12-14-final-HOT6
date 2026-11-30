package com.back.nbe1214finalhot6.domain.cashback.dto;

import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Source;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;

/** 월 배정을 채울 때 참고하는 달의 비율. 지난 해들의 결제 흐름이며 예측 계산에는 쓰지 않는다. */
public record MonthRatioResponse(
    @Schema(description = "1~12월의 비율(1 = 그 해의 달 평균, 하루 평균 기준). 쓸 수 있는 해가 없으면 빈 목록")
        List<BigDecimal> ratios,
    @Schema(description = "평균에 넣은 해. 최근 해부터") List<BasisYear> basis) {

  public record BasisYear(
      int year, @Schema(description = "그 해에 12달이 모두 있는 자료") List<Source> sources) {}
}
