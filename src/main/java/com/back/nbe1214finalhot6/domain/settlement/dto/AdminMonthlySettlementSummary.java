package com.back.nbe1214finalhot6.domain.settlement.dto;

/** 한 달 월 정산 전체의 합계. 지급 완료와 대기를 나눠서 센다. 정산이 없는 달은 모두 0이다. */
public record AdminMonthlySettlementSummary(
    Long paidCount, Long pendingCount, Long paidAmount, Long pendingAmount) {}
