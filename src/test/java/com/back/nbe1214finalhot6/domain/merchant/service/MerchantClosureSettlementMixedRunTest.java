package com.back.nbe1214finalhot6.domain.merchant.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.dto.ClosureSettlementRunResult;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosure;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.settlement.entity.DailySettlement;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.repository.AccountRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

// docker compose 의 PostgreSQL 이 켜져 있어야 한다. 테스트 전용 DB(devpay_test)를 사용한다.
@IntegrationTest
@Transactional
class MerchantClosureSettlementMixedRunTest {

  private long nextOwnerId = 9_550L;

  @Autowired private MerchantClosureSettlementService settlementService;
  @Autowired private MerchantRepository merchantRepository;
  @Autowired private MerchantClosureRepository closureRepository;
  @Autowired private AccountRepository accountRepository;
  @Autowired private DailySettlementRepository dailySettlementRepository;
  @Autowired private MutableClock clock;

  @Test
  @DisplayName("한 번의 실행에서 대기, 해지, 보류가 섞여 있어도 가맹점마다 맞는 결과로 세고 상태를 바꾼다")
  void 여러_상태가_섞인_실행() {
    LocalDate closureDate = LocalDate.now(clock).minusDays(3);

    Long waitingId = saveClosingMerchant(LocalDateTime.now(clock));

    Long readyId = saveClosingMerchant(closureDate.atTime(10, 0));
    saveDaily(readyId, closureDate.minusDays(1), 30_000);
    saveDaily(readyId, closureDate, 10_000);

    Long heldId = saveClosingMerchant(closureDate.atTime(10, 0));
    saveDaily(heldId, closureDate.minusDays(1), 5_000);
    dailySettlementRepository.save(
        DailySettlement.create(heldId, closureDate, 0, 20_000, 0, LocalDateTime.now(clock)));

    ClosureSettlementRunResult result = settlementService.run();

    assertThat(result.waiting()).isEqualTo(1);
    assertThat(result.closed()).isEqualTo(1);
    assertThat(result.held()).isEqualTo(1);
    assertThat(result.dailyIncomplete()).isZero();
    assertThat(result.failed()).isZero();
    assertThat(result.heldMerchantIds()).containsExactly(heldId);
    assertThat(statusOf(waitingId)).isEqualTo(MerchantStatus.CLOSING);
    assertThat(statusOf(readyId)).isEqualTo(MerchantStatus.CLOSED);
    assertThat(statusOf(heldId)).isEqualTo(MerchantStatus.CLOSING);
  }

  private Long saveClosingMerchant(LocalDateTime requestedAt) {
    Long ownerId = nextOwnerId++;
    Long merchantId =
        merchantRepository
            .save(Merchant.create(ownerId, "해지 정산 혼합 가맹점", "인천광역시 남동구 1", true))
            .getId();
    accountRepository.save(Account.createEmpty(ownerId, LocalDateTime.now(clock)));
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);
    closureRepository.save(MerchantClosure.create(merchantId, requestedAt));
    return merchantId;
  }

  private void saveDaily(Long merchantId, LocalDate date, long paymentTotal) {
    dailySettlementRepository.save(
        DailySettlement.create(merchantId, date, paymentTotal, 0, 0, LocalDateTime.now(clock)));
  }

  private MerchantStatus statusOf(Long merchantId) {
    return merchantRepository.findStatusById(merchantId).orElseThrow();
  }
}
