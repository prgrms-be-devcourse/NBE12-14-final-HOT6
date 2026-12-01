package com.back.nbe1214finalhot6.domain.merchant.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

// docker compose 의 PostgreSQL 이 켜져 있어야 한다. 테스트 전용 DB(devpay_test)를 사용한다.
@IntegrationTest
@Transactional
class MerchantRepositoryTest {

  private long nextOwnerId = 9_700L;

  @Autowired private MerchantRepository merchantRepository;

  @Test
  @DisplayName("상태로 조회하면 그 상태의 가맹점만 ID 오름차순으로 나온다")
  void 상태로_조회하면_오래된_순() {
    Long first = save();
    Long active = save();
    Long second = save();
    close(first);
    close(second);

    List<Long> closingIds =
        merchantRepository.findByStatusOrderByIdAsc(MerchantStatus.CLOSING).stream()
            .map(Merchant::getId)
            .filter(id -> List.of(first, active, second).contains(id))
            .toList();

    assertThat(closingIds).containsExactly(first, second);
  }

  @Test
  @DisplayName("점주의 가맹점 상태만 읽고, 가맹점이 없으면 비어 있다")
  void 점주의_가맹점_상태() {
    Long ownerId = nextOwnerId;
    Long merchantId = save();

    assertThat(merchantRepository.findStatusByOwnerId(ownerId)).contains(MerchantStatus.ACTIVE);

    close(merchantId);

    assertThat(merchantRepository.findStatusByOwnerId(ownerId)).contains(MerchantStatus.CLOSING);
    assertThat(merchantRepository.findStatusByOwnerId(987_654_321L)).isEmpty();
  }

  private Long save() {
    return merchantRepository
        .save(Merchant.create(nextOwnerId++, "저장소 시험 가맹점", "인천광역시 남동구 1", true))
        .getId();
  }

  private void close(Long merchantId) {
    merchantRepository.updateStatusIfCurrent(
        merchantId, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);
  }
}
