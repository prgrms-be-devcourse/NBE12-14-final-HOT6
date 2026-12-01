package com.back.nbe1214finalhot6.domain.merchant.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.dto.ClosurePreviewResponse;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

// docker compose 의 PostgreSQL 이 켜져 있어야 한다. 테스트 전용 DB(devpay_test)를 사용한다.
@IntegrationTest
@Transactional
class MerchantClosurePreviewEdgeTest {

  @Autowired private MerchantClosureService closureService;
  @Autowired private MerchantRepository merchantRepository;

  @Test
  @DisplayName("점주가 없는 가맹점은 계좌가 없어 잔액 0원으로 보고, 정산 이력이 없으면 바로 신청할 수 있다")
  void 점주가_없는_가맹점_미리보기() {
    Long merchantId =
        merchantRepository
            .save(Merchant.create(null, "공공데이터 가맹점", "인천광역시 남동구 1", true))
            .getId();

    ClosurePreviewResponse preview = closureService.preview(merchantId);

    assertThat(preview.status()).isEqualTo(MerchantStatus.ACTIVE);
    assertThat(preview.accountBalance()).isZero();
    assertThat(preview.unpaidAmount()).isZero();
    assertThat(preview.offsettableAmount()).isZero();
    assertThat(preview.carryDebt()).isZero();
    assertThat(preview.shortfall()).isZero();
    assertThat(preview.closable()).isTrue();
  }

  @Test
  @DisplayName("이미 해지를 신청한 가맹점도 미리보기는 거절하지 않고 현재 상태를 보여 준다")
  void 해지_진행_중에도_미리보기() {
    Long merchantId =
        merchantRepository
            .save(Merchant.create(9_650L, "해지 진행 중 가맹점", "인천광역시 남동구 1", true))
            .getId();
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);

    ClosurePreviewResponse preview = closureService.preview(merchantId);

    assertThat(preview.status()).isEqualTo(MerchantStatus.CLOSING);
  }
}
