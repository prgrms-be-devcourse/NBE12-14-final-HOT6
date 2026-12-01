package com.back.nbe1214finalhot6.domain.merchant.dto;

import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import java.time.LocalDateTime;

/**
 * 운영자가 보는 해지 정산 한 줄(가맹점 하나). 해지가 끝나기 전이면 완료 시각이 null 이다.
 *
 * @param deductionTotal 해지 정산이 부족분을 갚으려고 지급액에서 차감한 금액의 합
 * @param payoutTotal 그 가맹점의 월 정산 지급액 합계(해지 정산이 만든 건 포함)
 */
public record AdminClosureItem(
    Long merchantId,
    String merchantName,
    MerchantStatus status,
    LocalDateTime requestedAt,
    LocalDateTime closedAt,
    long deductionTotal,
    long payoutTotal) {

  public static AdminClosureItem of(AdminClosureRow row, long deductionTotal, long payoutTotal) {
    return new AdminClosureItem(
        row.merchantId(),
        row.merchantName(),
        row.status(),
        row.requestedAt(),
        row.closedAt(),
        deductionTotal,
        payoutTotal);
  }
}
