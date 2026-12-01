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
class MerchantClosureSettlementFailureTest {

  private long nextOwnerId = 9_450L;

  @Autowired private MerchantClosureSettlementService settlementService;
  @Autowired private MerchantRepository merchantRepository;
  @Autowired private MerchantClosureRepository closureRepository;
  @Autowired private AccountRepository accountRepository;
  @Autowired private DailySettlementRepository dailySettlementRepository;
  @Autowired private MutableClock clock;

  @Test
  @DisplayName("한 가맹점의 정산이 실패해도 실패로 세고 다른 가맹점은 계속 정산한다")
  void 한_곳이_실패해도_나머지는_계속_처리() {
    LocalDate closureDate = LocalDate.now(clock).minusDays(3);
    Long brokenId = saveClosingMerchantWithoutClosureRecord();
    Long healthyId = saveClosingMerchant(closureDate.atTime(10, 0));
    saveDaily(healthyId, closureDate, 10_000);

    ClosureSettlementRunResult result = settlementService.run();

    assertThat(result.failed()).isEqualTo(1);
    assertThat(result.closed()).isEqualTo(1);
    assertThat(result.held()).isZero();
    assertThat(statusOf(brokenId)).isEqualTo(MerchantStatus.CLOSING);
    assertThat(statusOf(healthyId)).isEqualTo(MerchantStatus.CLOSED);
  }

  // 해지 신청 기록이 없는 해지 진행 중 가맹점. 정산하려고 신청일을 찾는 단계에서 실패한다
  private Long saveClosingMerchantWithoutClosureRecord() {
    Long ownerId = nextOwnerId++;
    Long merchantId =
        merchantRepository
            .save(Merchant.create(ownerId, "신청 기록 없는 가맹점", "인천광역시 남동구 1", true))
            .getId();
    accountRepository.save(Account.createEmpty(ownerId, LocalDateTime.now(clock)));
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);
    return merchantId;
  }

  private Long saveClosingMerchant(LocalDateTime requestedAt) {
    Long merchantId = saveClosingMerchantWithoutClosureRecord();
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
