package com.back.nbe1214finalhot6.domain.wallet.service;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 지갑 흐름(충전·환불·탈퇴 정산)의 락 대기 상한. 지금 열려 있는 트랜잭션에만 PostgreSQL {@code lock_timeout} 을 건다.
 *
 * <p>지갑 → 계좌 순서의 행 락을 기다리다 상한을 넘으면 PostgreSQL 이 55P03 으로 끊고, 컨트롤러 단계에서 WAL-010 으로 바뀐다. 상한은 트랜잭션 전체에
 * 하나다. 값은 {@code wallet.lock-timeout-ms}(기본 2000)이고 0 이하면 걸지 않는다(개선 전과 같은 동작, 비교 측정용).
 *
 * <p>{@code set_config(..., true)} 는 {@code SET LOCAL} 과 같아서 트랜잭션이 끝나면 저절로 풀린다. 커넥션 풀에 설정이 남지 않으므로 다른 요청·다른
 * 도메인에는 영향이 없다. 트랜잭션 안에서 호출해야 한다.
 */
@Component
public class WalletLockTimeout {

  private final EntityManager entityManager;
  private final long millis;

  public WalletLockTimeout(
      EntityManager entityManager, @Value("${wallet.lock-timeout-ms:2000}") long millis) {
    this.entityManager = entityManager;
    this.millis = millis;
  }

  /** 현재 트랜잭션의 락 대기 상한을 건다. 설정값이 0 이하면 아무것도 하지 않는다. */
  public void applyToCurrentTransaction() {
    if (millis <= 0) {
      return;
    }
    entityManager
        .createNativeQuery("select set_config('lock_timeout', :value, true)")
        .setParameter("value", millis + "ms")
        .getSingleResult();
  }
}
