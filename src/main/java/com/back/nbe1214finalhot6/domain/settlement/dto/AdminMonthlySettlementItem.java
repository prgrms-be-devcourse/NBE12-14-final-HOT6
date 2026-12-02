package com.back.nbe1214finalhot6.domain.settlement.dto;

import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import java.time.LocalDateTime;

/** 운영자가 보는 월 정산 한 줄(가맹점 하나). 지급 전이면 지급 시각이 null 이다. */
public record AdminMonthlySettlementItem(
    Long merchantId,
    String merchantName,
    Long payoutAmount,
    MonthlySettlementStatus status,
    LocalDateTime paidAt) {}
