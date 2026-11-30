package com.back.nbe1214finalhot6.domain.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 재가입 제한 기간이 지난 비교값을 하루 한 번 지운다. 서버가 평일 낮에만 켜져 있어 낮 12시에 돌린다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class RejoinHashPurgeScheduler {

  private final RejoinRestriction rejoinRestriction;

  @Scheduled(cron = "0 0 12 * * *", zone = "Asia/Seoul")
  public void purge() {
    int purged = rejoinRestriction.purgeExpiredHashes();
    if (purged > 0) {
      log.info("재가입 확인용 비교값 삭제 users={}", purged);
    }
  }
}
