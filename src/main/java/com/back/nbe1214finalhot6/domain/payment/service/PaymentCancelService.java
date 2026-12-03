package com.back.nbe1214finalhot6.domain.payment.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.Payment;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentTimeouts;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import static com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode.PAYMENT_MERCHANT_MISMATCH;
import static com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode.PAYMENT_NOT_CANCELABLE;
import static com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode.PAYMENT_NOT_FOUND;

@RequiredArgsConstructor
@Service
@Slf4j
public class PaymentCancelService {

  private final PaymentRepository paymentRepository;
  private final WalletService walletService;
  private final CashbackService cashbackService;
  private final MerchantService merchantService;
  private final PaymentLockTimeout lockTimeout;
  private final Clock clock;

  // 결제 취소 (단일 트랜잭션). 락 순서: 결제 → 지갑 → 예산
  // 결제 T2 와 같은 시간 제한: 트랜잭션 3초(payment.tx-timeout-seconds, -1 이면 끔) + 락 대기 2초(payment.lock-timeout-ms, 0 이면 끔).
  // 넘으면 전부 롤백(환급·적립 취소 없음)되고 락 대기 초과는 PAY-005(503), 시간 초과는 PAY-004(408)다.
  // 취소는 같은 요청을 다시 보내도 안전하다(이미 취소됐으면 기존 결과 반환). 새 멱등키가 필요 없다
  @Transactional(timeoutString = "${payment.tx-timeout-seconds:3}")
  public PaymentResponse cancel(Long merchantId, Long paymentId) {
    try {
      return cancelInTransaction(merchantId, paymentId);
    } catch (RuntimeException e) {
      // 시간 제한에 걸린 실패만 코드가 있는 예외로 바꾼다(롤백은 그대로). 그 밖의 예외는 그대로 던진다
      Optional<BusinessException> timeout = PaymentTimeouts.toBusiness(e);
      if (timeout.isPresent()) {
        log.warn("결제 취소 시간 제한 초과 paymentId={} code={}",
            paymentId, timeout.get().getErrorCode().getCode());
        throw timeout.get();
      }
      throw e;
    }
  }

  private PaymentResponse cancelInTransaction(Long merchantId, Long paymentId) {
    // 첫 락(결제 행)을 잡기 전에 건다. 이 트랜잭션에만 적용되고 끝나면 풀린다
    lockTimeout.applyToCurrentTransaction();

    Payment payment = paymentRepository
        .findByIdWithLock(paymentId)
        .orElseThrow(() -> new BusinessException(PAYMENT_NOT_FOUND));

    if (!payment.getMerchantId().equals(merchantId)) {
      throw new BusinessException(PAYMENT_MERCHANT_MISMATCH);
    }

    // 중복 취소: 에러 없이 기존 결과 반환
    if (payment.getStatus() == PaymentStatus.CANCELED) {
      return PaymentResponse.of(payment);
    }
    if (payment.getStatus() != PaymentStatus.COMPLETED) {
      throw new BusinessException(PAYMENT_NOT_CANCELABLE);
    }

    // 해지 신청 중(CLOSING)과 해지 뒤(CLOSED)에는 취소하지 않는다.
    // 없으면 MER-001, 해지 진행 중이면 MER-003, 해지됐으면 MER-004.
    merchantService.assertActive(merchantId);

    walletService.creditPaymentCancel(
        payment.getWalletId(),
        payment.getWalletUsedAmount(),
        payment.getCashbackUsedAmount(),
        paymentId);

    cashbackService.cancel(paymentId);

    payment.cancel(LocalDateTime.now(clock));

    // 마지막 UPDATE 를 커밋 직전이 아니라 여기서 보낸다. 시간 제한은 문장을 보내는 순간 걸리는데, 커밋 중에 걸리면
    // cancel() 의 try 밖이라 PAY-004 로 바꾸지 못하고 COM-010 으로 나가기 때문이다
    paymentRepository.flush();

    return PaymentResponse.of(payment);
  }
}
