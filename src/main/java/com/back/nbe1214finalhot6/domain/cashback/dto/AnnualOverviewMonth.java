package com.back.nbe1214finalhot6.domain.cashback.dto;

import java.math.BigDecimal;

/**
 * 연간 그래프의 한 달. 배정하지 않은 달은 금액이 모두 0 이다.
 *
 * @param assigned 월 예산을 배정했는지
 * @param baseRate 그 달의 기본 요율(소수 비율). 배정하지 않았거나 없으면 null
 * @param forecastAmount 달 단위 예상 소모(원). 이번 달은 달 예상에서 집행·확보를 뺀 나머지. 지난 달이나 계산할 수 없으면 null
 * @param shortageAmount 집행 + 확보 + 예상 소모가 (배정 + 이월 유입 - 이월 유출 - 대비금)을 넘는 금액(예상 소모가 상한). 지난 달과 배정하지 않은 달은 0
 */
public record AnnualOverviewMonth(
    int month,
    boolean assigned,
    long allocatedAmount,
    long carriedInAmount,
    long carriedOutAmount,
    long paidAmount,
    long reservedAmount,
    long contingencyAmount,
    BigDecimal baseRate,
    Long forecastAmount,
    long shortageAmount) {}
