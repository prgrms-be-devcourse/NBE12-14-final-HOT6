package com.back.nbe1214finalhot6.domain.merchant.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.common.response.PageResponse;
import com.back.nbe1214finalhot6.domain.merchant.dto.AdminClosureItem;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosure;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosureDeduction;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureDeductionRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import com.back.nbe1214finalhot6.domain.settlement.repository.MonthlySettlementRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

// docker compose 의 PostgreSQL 이 켜져 있어야 한다. 테스트 전용 DB(devpay_test)를 사용한다.
// 다른 테스트의 해지 기록과 섞이지 않도록 이 테스트가 만든 가맹점만 골라서 확인한다.
@IntegrationTest
@Transactional
class AdminClosureQueryServiceTest {

  private long nextOwnerId = 9_700L;

  @Autowired private AdminClosureQueryService queryService;
  @Autowired private MerchantRepository merchantRepository;
  @Autowired private MerchantClosureRepository closureRepository;
  @Autowired private MerchantClosureDeductionRepository deductionRepository;
  @Autowired private MonthlySettlementRepository monthlySettlementRepository;
  @Autowired private MutableClock clock;

  @Test
  @DisplayName("해지 목록은 최근에 신청한 순으로 보여 주고 가맹점마다 차감액과 지급액의 합을 붙인다")
  void 최근_신청순_목록과_합계() {
    LocalDateTime now = LocalDateTime.now(clock);
    Long older = saveClosingMerchant("가 가맹점", now.minusDays(5));
    Long newer = saveClosingMerchant("나 가맹점", now.minusDays(2));
    deductionRepository.save(
        MerchantClosureDeduction.create(older, LocalDate.of(2025, 1, 1), 10_000, now));
    deductionRepository.save(
        MerchantClosureDeduction.create(older, LocalDate.of(2025, 2, 1), 5_000, now));
    monthlySettlementRepository.save(
        MonthlySettlement.create(older, LocalDate.of(2025, 1, 1), 100_000, now));
    monthlySettlementRepository.save(
        MonthlySettlement.create(older, LocalDate.of(2025, 2, 1), 50_000, now));

    PageResponse<AdminClosureItem> result = queryService.getClosures(0, 50);

    List<AdminClosureItem> items = result.content();
    AdminClosureItem olderItem = itemOf(items, older);
    AdminClosureItem newerItem = itemOf(items, newer);
    assertThat(items.indexOf(newerItem)).isLessThan(items.indexOf(olderItem));
    assertThat(olderItem.merchantName()).isEqualTo("가 가맹점");
    assertThat(olderItem.status()).isEqualTo(MerchantStatus.CLOSING);
    assertThat(olderItem.closedAt()).isNull();
    assertThat(olderItem.deductionTotal()).isEqualTo(15_000);
    assertThat(olderItem.payoutTotal()).isEqualTo(150_000);
    assertThat(newerItem.deductionTotal()).isZero();
    assertThat(newerItem.payoutTotal()).isZero();
  }

  @Test
  @DisplayName("해지가 끝난 가맹점은 완료 시각을 보여 준다")
  void 해지_완료_시각() {
    LocalDateTime now = LocalDateTime.now(clock);
    Long merchantId = saveClosingMerchant("가 가맹점", now.minusDays(3));
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.CLOSING, MerchantStatus.CLOSED);
    closureRepository.markClosed(merchantId, now.minusDays(2));

    AdminClosureItem item = itemOf(queryService.getClosures(0, 50).content(), merchantId);

    assertThat(item.status()).isEqualTo(MerchantStatus.CLOSED);
    assertThat(item.closedAt()).isNotNull();
  }

  @Test
  @DisplayName("한 페이지 크기는 최대 50으로 줄이고, 음수 페이지는 첫 페이지로 본다")
  void 크기_상한과_음수_페이지() {
    PageResponse<AdminClosureItem> result = queryService.getClosures(-3, 1_000);

    assertThat(result.size()).isEqualTo(50);
    assertThat(result.page()).isZero();
  }

  private Long saveClosingMerchant(String name, LocalDateTime requestedAt) {
    Long merchantId =
        merchantRepository
            .save(Merchant.create(nextOwnerId++, name, "인천광역시 남동구 1", true))
            .getId();
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);
    closureRepository.save(MerchantClosure.create(merchantId, requestedAt));
    return merchantId;
  }

  private static AdminClosureItem itemOf(List<AdminClosureItem> items, Long merchantId) {
    return items.stream()
        .filter(item -> item.merchantId().equals(merchantId))
        .findFirst()
        .orElseThrow();
  }
}
