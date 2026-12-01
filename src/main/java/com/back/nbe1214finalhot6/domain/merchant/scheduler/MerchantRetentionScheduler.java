package com.back.nbe1214finalhot6.domain.merchant.scheduler;

import com.back.nbe1214finalhot6.domain.merchant.service.MerchantRetention;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 보존 기간이 지난 해지 가맹점을 하루 한 번 익명화한다. 서버가 평일 낮에만 켜져 있어 낮 12시에 돌린다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class MerchantRetentionScheduler {

  private final MerchantRetention retention;

  @Scheduled(cron = "0 0 12 * * *", zone = "Asia/Seoul")
  public void anonymize() {
    int anonymized = retention.anonymizeExpired();
    if (anonymized > 0) {
      log.info("보존 기간이 지난 해지 가맹점 익명화 count={}", anonymized);
    }
  }
}
