package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.entity.WithdrawnUserArchive;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.WithdrawnUserArchiveRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원을 탈퇴 상태로 바꾸고 개인정보를 비우며 리프레시 토큰을 모두 폐기한다. 이용자 탈퇴와 점주 탈퇴가 함께 쓴다.
 *
 * <ol>
 *   <li>이름·이메일·전화번호를 암호화해 보관 테이블에 저장한다
 *   <li>회원 정보에는 이메일·전화번호의 비교값만 남기고, 이름은 번호로 바꾸고, 나머지 개인정보·비밀번호·PIN 은 빈 값으로 만든다
 * </ol>
 *
 * <p>행은 지우지 않는다. 결제·지갑·계좌·정산 기록이 회원 번호로 이어져 있다.
 */
@Service
@RequiredArgsConstructor
public class WithdrawnUserAnonymizer {

  private static final String ANONYMOUS_NAME_PREFIX = "탈퇴회원";

  private final UserRepository userRepository;
  private final WithdrawnUserArchiveRepository archiveRepository;
  private final PersonalDataCipher cipher;
  private final RefreshTokenService refreshTokenService;

  /**
   * @param user 같은 트랜잭션에서 읽은, 탈퇴 전의 회원
   * @throws BusinessException 그 사이 이미 탈퇴했으면 AUTH-004. 호출한 트랜잭션 전체가 롤백된다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void withdraw(User user, LocalDateTime now) {
    Long userId = user.getId();
    archiveRepository.save(
        WithdrawnUserArchive.of(
            userId,
            cipher.encrypt(user.getName()),
            cipher.encrypt(user.getEmail()),
            cipher.encrypt(user.getPhone()),
            now));
    int changed =
        userRepository.anonymize(
            userId,
            ANONYMOUS_NAME_PREFIX + userId,
            cipher.hash(user.getEmail()),
            cipher.hash(user.getPhone()),
            now,
            UserStatus.ACTIVE,
            UserStatus.WITHDRAWN);
    if (changed != 1) {
      throw new BusinessException(AuthErrorCode.WITHDRAWN_USER);
    }
    // 탈퇴한 계정의 로그인은 이어 갈 수 없게 한다
    refreshTokenService.revokeAll(userId);
  }
}
