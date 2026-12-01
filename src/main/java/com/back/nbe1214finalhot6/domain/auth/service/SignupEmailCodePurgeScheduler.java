package com.back.nbe1214finalhot6.domain.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 가입을 마치지 않아 남은 이메일 인증 기록을 하루 한 번 지운다. 서버가 평일 낮에만 켜져 있어 낮 12시에 돌린다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SignupEmailCodePurgeScheduler {

  private final SignupEmailCodeService emailCodes;

  @Scheduled(cron = "0 0 12 * * *", zone = "Asia/Seoul")
  public void purge() {
    int purged = emailCodes.purgeExpired();
    if (purged > 0) {
      log.info("만료된 가입 이메일 인증 기록 삭제 count={}", purged);
    }
  }
}
