package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.Collection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 탈퇴한 뒤 다시 가입하기까지의 제한과, 제한에 쓰는 비교값의 정리. */
@Component
@RequiredArgsConstructor
public class RejoinRestriction {

  /** 탈퇴한 시각부터 이 기간이 지나야 같은 이메일·전화번호로 가입할 수 있다 */
  public static final Period WAIT = Period.ofMonths(1);

  private final UserRepository userRepository;
  private final PersonalDataCipher cipher;
  private final Clock clock;

  /**
   * 주어진 계정 종류에서 같은 이메일이나 전화번호로 탈퇴한 지 {@link #WAIT}이 지나지 않았으면 거절한다.
   *
   * @throws BusinessException AUTH-009
   */
  public void check(Collection<UserRole> roles, String email, String phone) {
    LocalDateTime now = LocalDateTime.now(clock);
    userRepository
        .findLatestWithdrawnAt(roles, cipher.hash(email), cipher.hash(phone))
        .filter(latest -> now.isBefore(latest.plus(WAIT)))
        .ifPresent(
            latest -> {
              throw new BusinessException(AuthErrorCode.REJOIN_TOO_EARLY);
            });
  }

  /** 제한 기간이 지난 비교값을 지운다. 지운 회원 수를 돌려준다. */
  @Transactional
  public int purgeExpiredHashes() {
    return userRepository.clearExpiredHashes(LocalDateTime.now(clock));
  }
}
