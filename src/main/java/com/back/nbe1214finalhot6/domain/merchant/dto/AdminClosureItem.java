package com.back.nbe1214finalhot6.domain.merchant.dto;

import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import java.time.LocalDateTime;

/**
 * 운영자가 보는 해지 정산 한 줄(가맹점 하나). 해지가 끝나기 전이면 완료 시각이 null 이다.
 *
 * @param deductionTotal 해지 정산이 부족분을 갚으려고 지급액에서 차감한 금액의 합
 * @param paidPayoutTotal 점주 계좌로 이미 지급한 월 정산 금액의 합(지급 완료만)
 * @param pendingPayoutTotal 아직 지급하지 못한 월 정산 금액의 합(지급 대기)
 */
public record AdminClosureItem(
    Long merchantId,
    String merchantName,
    MerchantStatus status,
    LocalDateTime requestedAt,
    LocalDateTime closedAt,
    long deductionTotal,
    long paidPayoutTotal,
    long pendingPayoutTotal) {

  public static AdminClosureItem of(
      AdminClosureRow row, long deductionTotal, long paidPayoutTotal, long pendingPayoutTotal) {
    return new AdminClosureItem(
        row.merchantId(),
        row.merchantName(),
        row.status(),
        row.requestedAt(),
        row.closedAt(),
        deductionTotal,
        paidPayoutTotal,
        pendingPayoutTotal);
  }
}
