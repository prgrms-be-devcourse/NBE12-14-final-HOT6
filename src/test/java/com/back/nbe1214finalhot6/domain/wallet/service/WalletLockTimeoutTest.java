package com.back.nbe1214finalhot6.domain.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.entity.Wallet;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletErrorCode;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletTimeouts;
import com.back.nbe1214finalhot6.domain.wallet.repository.AccountRepository;
import com.back.nbe1214finalhot6.domain.wallet.repository.ChargeRepository;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 다른 트랜잭션이 지갑 행 락을 쥐고 있을 때의 충전. 락 대기 상한(2초)이 걸려 있으면 오래 기다리지 않고 WAL-010 계열 실패로 끝나야 하고, 실패한 요청은 통째로
 * 롤백돼 돈이 움직이지 않아야 한다.
 */
@IntegrationTest
class WalletLockTimeoutTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 21, 10, 0);
  private static final long HOLD_MS = 3_500;

  @Autowired ChargeService chargeService;
  @Autowired WalletRepository walletRepository;
  @Autowired AccountRepository accountRepository;
  @Autowired ChargeRepository chargeRepository;
  @Autowired DataSource dataSource;

  @Test
  @DisplayName("다른 트랜잭션이 지갑 락을 쥐고 있으면 충전은 락 대기 상한(2초) 안에 WAL-010 으로 실패하고 돈은 그대로다")
  void 충전_락대기_초과() throws Exception {
    Long userId = 9_601L;
    Long walletId = walletRepository.save(Wallet.create(userId, NOW)).getId();
    accountRepository.save(Account.create(userId, NOW));
    long accountBefore = accountRepository.findByUserId(userId).orElseThrow().getBalance();

    CountDownLatch acquired = new CountDownLatch(1);
    CompletableFuture<Void> holder = holdWalletLock(walletId, acquired);
    assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();

    long start = System.nanoTime();
    assertThatThrownBy(() -> chargeService.charge(walletId, 10_000L, "lock-timeout-charge"))
        .satisfies(
            e -> assertThat(WalletTimeouts.classify(e)).contains(WalletErrorCode.LOCK_TIMEOUT));
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

    // 상한(2초)에 가깝게 끊기고, 락을 쥔 시간(3.5초)을 다 기다리지 않는다
    assertThat(elapsedMs).isBetween(1_800L, 3_000L);

    holder.get(10, TimeUnit.SECONDS);
    // 실패한 충전은 통째로 롤백된다: 잔액·충전 기록·계좌 모두 그대로
    assertThat(walletRepository.findById(walletId).orElseThrow().getBalance()).isZero();
    assertThat(chargeRepository.findByWalletIdAndIdempotencyKey(walletId, "lock-timeout-charge"))
        .isEmpty();
    assertThat(accountRepository.findByUserId(userId).orElseThrow().getBalance())
        .isEqualTo(accountBefore);
  }

  @Test
  @DisplayName("락이 풀린 뒤 같은 멱등키로 다시 요청하면 정상으로 처리된다")
  void 실패한_뒤_같은_키로_재시도() throws Exception {
    Long userId = 9_602L;
    Long walletId = walletRepository.save(Wallet.create(userId, NOW)).getId();
    accountRepository.save(Account.create(userId, NOW));

    CountDownLatch acquired = new CountDownLatch(1);
    CompletableFuture<Void> holder = holdWalletLock(walletId, acquired);
    assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();
    assertThatThrownBy(() -> chargeService.charge(walletId, 10_000L, "retry-key"))
        .satisfies(
            e -> assertThat(WalletTimeouts.classify(e)).contains(WalletErrorCode.LOCK_TIMEOUT));
    holder.get(10, TimeUnit.SECONDS);

    ChargeResult retried = chargeService.charge(walletId, 10_000L, "retry-key");

    assertThat(retried.amount()).isEqualTo(10_000L);
    assertThat(walletRepository.findById(walletId).orElseThrow().getBalance()).isEqualTo(10_000L);
  }

  // 별도 스레드가 지갑 행을 FOR UPDATE 로 잡고 HOLD_MS 뒤에 커밋한다(테스트 풀 2개 중 1개를 쓴다)
  private CompletableFuture<Void> holdWalletLock(Long walletId, CountDownLatch acquired) {
    return CompletableFuture.runAsync(
        () -> {
          try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement =
                connection.prepareStatement("select id from wallet where id = ? for update")) {
              statement.setLong(1, walletId);
              statement.executeQuery().close();
            }
            acquired.countDown();
            Thread.sleep(HOLD_MS);
            connection.commit();
          } catch (Exception e) {
            throw new IllegalStateException(e);
          } finally {
            acquired.countDown();
          }
        });
  }
}
