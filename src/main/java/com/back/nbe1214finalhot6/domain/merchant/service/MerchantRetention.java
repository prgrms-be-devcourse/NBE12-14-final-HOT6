package com.back.nbe1214finalhot6.domain.merchant.service;

import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Period;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 해지한 가맹점의 이름·주소·좌표를 보존 기간까지만 남긴다.
 *
 * <p>해지가 끝난 시각부터 센다. 그 시각을 남기기 전에 해지한 가맹점은 해지를 신청한 시각부터 센다.
 */
@Component
@RequiredArgsConstructor
public class MerchantRetention {

  public static final Period RETENTION = Period.ofYears(5);

  private final MerchantRepository merchantRepository;
  private final Clock clock;

  /** 보존 기간이 지난 해지 완료 가맹점을 익명화한다. 바꾼 가맹점 수를 돌려준다. 행은 지우지 않는다. */
  @Transactional
  public int anonymizeExpired() {
    return merchantRepository.anonymizeClosedBefore(
        LocalDateTime.now(clock).minus(RETENTION),
        MerchantStatus.CLOSED,
        Merchant.ANONYMOUS_NAME_PREFIX);
  }
}
