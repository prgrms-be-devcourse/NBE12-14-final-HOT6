package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.domain.auth.repository.WithdrawnUserArchiveRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 탈퇴한 회원의 보관 정보를 보관 기간까지만 남긴다. */
@Component
@RequiredArgsConstructor
public class WithdrawnArchiveRetention {

  private final WithdrawnUserArchiveRepository archiveRepository;
  private final Clock clock;

  /** 보관 기간이 지난 정보를 지운다. 지운 건수를 돌려준다. 회원 행과 결제·지갑·계좌·정산 기록은 지우지 않는다. */
  @Transactional
  public int purgeExpired() {
    return archiveRepository.deleteExpired(LocalDateTime.now(clock));
  }
}
