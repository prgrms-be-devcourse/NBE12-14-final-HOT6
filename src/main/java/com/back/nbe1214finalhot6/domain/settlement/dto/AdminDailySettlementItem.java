package com.back.nbe1214finalhot6.domain.settlement.dto;

/** 운영자가 보는 일 정산 한 줄(가맹점 하나). 조회 쿼리의 결과이고 가맹점 이름을 함께 담는다. */
public record AdminDailySettlementItem(
    Long merchantId,
    String merchantName,
    Long paymentTotal,
    Long cancelTotal,
    Long netSales,
    Long carryIn,
    Long confirmedAmount,
    Long carryOut) {}
