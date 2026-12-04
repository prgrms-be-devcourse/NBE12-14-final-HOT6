package com.back.nbe1214finalhot6.domain.payment.service;


import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.payment.entity.Payment;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.back.nbe1214finalhot6.common.response.CommonErrorCode.RESOURCE_NOT_FOUND;


@RequiredArgsConstructor
@Service
public class PaymentFailureService {
    private final PaymentRepository paymentRepository;
    private final PaymentLockTimeout lockTimeout;

    //T2가 롤백된 뒤, 트랜잭션 밖에서 PROCESSING → FAILED와 failure_code를 기록합니다.
    @Transactional
    public void failure(Long paymentId, String failureCode) {
        Payment payment = paymentRepository.findByIdWithLock(paymentId)
                .orElseThrow(() -> new BusinessException(RESOURCE_NOT_FOUND));
        if (payment.getStatus() != PaymentStatus.PROCESSING) return; // 이미 다른 요청이 마무리함 → 건드리지 않음
        payment.failure(failureCode); // 변경 감지로 UPDATE
    }

    /**
     * 멈춘 PROCESSING 정리: 접수가 cutoff 보다 오래됐는데도 여전히 PROCESSING 이면 FAILED(PAY-004)로 바꾼다.
     *
     * <p>T2 는 원자적이라 PROCESSING 으로 남았다면 돈이 움직이지 않았다. 행 락을 잡고 상태와 시각을 다시 확인하므로, 그 사이 T2 가
     * 끝났거나 다른 곳이 이미 처리했으면 건드리지 않는다. 락 대기 상한(T2 와 같은 값)을 걸어, 누가 이 행을 쥐고 있어도 정리 작업이 오래
     * 막히지 않고 PAY-005 성격의 예외로 빠진다(호출한 쪽이 이번 건을 건너뛰고 다음 주기에 다시 본다).
     *
     * @return 이번에 FAILED 로 바꿨으면 true, 건드리지 않았으면 false
     */
    @Transactional
    public boolean failStale(Long paymentId, LocalDateTime cutoff) {
        lockTimeout.applyToCurrentTransaction();
        Payment payment = paymentRepository.findByIdWithLock(paymentId).orElse(null);
        if (payment == null
                || payment.getStatus() != PaymentStatus.PROCESSING
                || !payment.getRequestedAt().isBefore(cutoff)) {
            return false;
        }
        payment.failure(PaymentErrorCode.PAYMENT_TIMEOUT.getCode());
        return true;
    }
}
