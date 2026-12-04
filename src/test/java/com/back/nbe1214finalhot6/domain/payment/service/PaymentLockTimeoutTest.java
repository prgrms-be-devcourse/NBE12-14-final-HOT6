package com.back.nbe1214finalhot6.domain.payment.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentLockTimeoutTest {

  @Test
  @DisplayName("설정값이 0 이하면 락 대기 상한을 걸지 않는다(개선 전과 비교 측정용)")
  void 영_이하면_걸지_않는다() {
    EntityManager entityManager = mock(EntityManager.class);

    new PaymentLockTimeout(entityManager, 0).applyToCurrentTransaction();
    new PaymentLockTimeout(entityManager, -1).applyToCurrentTransaction();

    verifyNoInteractions(entityManager);
  }
}
