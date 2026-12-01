package com.back.nbe1214finalhot6.domain.merchant.dto;

import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import java.time.LocalDateTime;

/** 해지 신청 한 건과 가맹점 정보. 조회 쿼리의 결과이고, 금액 합계는 서비스가 붙여 {@link AdminClosureItem} 이 된다. */
public record AdminClosureRow(
    Long merchantId,
    String merchantName,
    MerchantStatus status,
    LocalDateTime requestedAt,
    LocalDateTime closedAt) {}
