package com.back.nbe1214finalhot6.domain.cashback.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 요율 인하 제안. 참고 정보이며 요율을 바꾸지 않는다.
 *
 * @param status 제안했는지, 아니면 제안하지 않는 이유
 * @param currentRate 지금 적용 중인 요율(소수 비율). 기본 요율이 없는 달이면 null
 * @param suggestedRate 제안 요율(소수 비율). {@code AVAILABLE} 이 아니면 null
 * @param dailyDemand 계산에 쓴 하루 예상 수요(소진 예측의 중앙)
 * @param noticeLineDate 지금 요율일 때의 대비금 도달 예상일. 월말까지 닿지 않으면 null
 */
public record RateSuggestionResponse(
    Status status,
    BigDecimal currentRate,
    BigDecimal suggestedRate,
    BigDecimal dailyDemand,
    LocalDate noticeLineDate) {

  public enum Status {
    /** 제안 요율이 있다 */
    AVAILABLE,
    /** 지금 요율로도 월말까지 대비금에 닿지 않는다 */
    NOT_NEEDED,
    /** 남은 예산이 이미 대비금 이하다 */
    BELOW_CONTINGENCY,
    /** 가장 낮은 단위까지 낮춰도 월말 전에 대비금에 닿는다 */
    NOT_ENOUGH,
    /** 이번 달 인하 횟수를 다 썼다 */
    LIMIT_REACHED,
    /** 적립 중단을 공지했거나 중단한 달이다 */
    NOT_ACTIVE,
    /** 이번 달 기본 요율이 없어 비교할 수 없다 */
    NO_RATE
  }
}
