package com.back.nbe1214finalhot6.domain.payment.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.Payment;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import com.back.nbe1214finalhot6.domain.qr.service.QrService;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

import static com.back.nbe1214finalhot6.common.response.CommonErrorCode.IDEMPOTENCY_IN_PROGRESS;
import static com.back.nbe1214finalhot6.common.response.CommonErrorCode.RESOURCE_NOT_FOUND;

@RequiredArgsConstructor
@Service
public class PaymentTxService {

  private final PaymentRepository paymentRepository;
  private final WalletService walletService;
  private final QrService qrService;
  private final CashbackService cashbackService;
  private final MerchantService merchantService;
  private final PaymentLockTimeout lockTimeout;
  private final Clock clock;

  // Transaction 2. 본처리 (T1 이 선점한 paymentId 행을 이어받아 처리)
  // 시간 제한 두 가지: 트랜잭션 전체 3초(timeoutString, payment.tx-timeout-seconds, -1 이면 끔)
  // + 락 대기 2초(아래 lockTimeout, payment.lock-timeout-ms, 0 이면 끔). 락 대기가 먼저 끊겨야 PAY-005 가 정확히 나온다
  @Transactional(timeoutString = "${payment.tx-timeout-seconds:3}")
  public PaymentResponse tx(Long paymentId) {
    // 첫 락(결제 행)을 잡기 전에 건다. 이 트랜잭션에만 적용되고 끝나면 풀린다
    lockTimeout.applyToCurrentTransaction();

    // 결제 행 락 조회 (paymentRepository.findByIdWithLock) 후 PROCESSING 인지 확인
    Payment payment = paymentRepository
                      .findByIdWithLock(paymentId)
                      .orElseThrow(() -> new BusinessException(RESOURCE_NOT_FOUND));
    if (payment.getStatus() != PaymentStatus.PROCESSING) {
      throw new BusinessException(IDEMPOTENCY_IN_PROGRESS);   // 이미 다른 요청이 처리함 → 진행하지 않음
    }
    // 해지 신청일이 지난 뒤에는 완료시키지 않는다. 검사한 시각을 그대로 완료 시각으로 쓴다
    LocalDateTime completedAt = LocalDateTime.now(clock);
    merchantService.assertCompletableOn(payment.getMerchantId(), completedAt.toLocalDate());

    // 락 순서: 결제 > 큐알 > 지갑 > 예산
    qrService.markUsed(payment.getQrToken(), payment.getRequestedAt());

    walletService.debitPayment(payment.getWalletId(), payment.getWalletUsedAmount(),
                               payment.getCashbackUsedAmount(), paymentId);

    boolean cashbackEligible = merchantService.isCashbackEligible(payment.getMerchantId());
    boolean selfPayment = merchantService.isOwnedBySamePerson(payment.getMerchantId(), payment.getWalletId());

    CashbackReserveResponse reserve = cashbackService.reserve(
      new CashbackReserveRequest(
              paymentId,
              payment.getWalletId(),
              cashbackEligible,
              payment.getWalletUsedAmount(),
              payment.getRequestedAt(),
              selfPayment
      )
    );
    payment.complete(
        payment.getWalletUsedAmount(),
        payment.getCashbackUsedAmount(),
        reserve.appliedPolicyId(),
        reserve.appliedRate(),
        reserve.earnedAmount(),
        reserve.payableAt(),
        reserve.exclusionReason().name(),
        completedAt);

    return PaymentResponse.of(payment);
  }
}
