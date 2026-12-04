package com.back.nbe1214finalhot6.domain.settlement.dto;

/** 하루 일 정산 전체의 합계. 정산이 없는 날은 모두 0이다. */
public record AdminDailySettlementSummary(
    Long merchantCount,
    Long paymentTotal,
    Long cancelTotal,
    Long netSales,
    Long confirmedAmount) {}
