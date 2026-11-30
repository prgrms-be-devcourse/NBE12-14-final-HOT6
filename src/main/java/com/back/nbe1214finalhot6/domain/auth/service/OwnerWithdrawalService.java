package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository.LockedUser;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantService;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 점주 탈퇴. 남은 돈을 환불하는 이용자 탈퇴({@link WithdrawalService})와 처리 내용이 달라 나눴다. 한 트랜잭션에서 아래를 처리한다.
 *
 * <ol>
 *   <li>회원 행을 잠근다. 가맹점 등록도 같은 행을 잠가, 상태를 확인한 뒤에 가맹점이 새로 생기지 않게 한다
 *   <li>가맹점이 없거나 해지 완료(CLOSED)인지 확인한다
 *   <li>지갑이 있으면 탈퇴 상태로 바꾼다. 점주는 충전·결제를 하지 않아 환급하는 단계가 없다
 *   <li>개인정보를 암호화해 분리 보관한 뒤 비우고 탈퇴 상태로 바꾼다({@link WithdrawnUserAnonymizer})
 * </ol>
 *
 * <p>모의계좌의 잔액·거래 기록과 가맹점·결제·정산 기록은 바꾸지 않는다.
 */
@Service
@RequiredArgsConstructor
public class OwnerWithdrawalService {

  private final UserRepository userRepository;
  private final MerchantService merchantService;
  private final WalletRepository walletRepository;
  private final WithdrawnUserAnonymizer anonymizer;
  private final Clock clock;

  /**
   * @throws BusinessException 이미 탈퇴(AUTH-004), 점주가 아님(COM-008), 가맹점이 해지 완료가 아님(AUTH-010)
   */
  @Transactional
  public void withdraw(Long userId) {
    requireActiveOwner(userId);
    merchantService.findStatusByOwner(userId).ifPresent(this::requireClosed);

    LocalDateTime now = LocalDateTime.now(clock);
    walletRepository.findByUserId(userId).ifPresent(wallet -> wallet.withdraw(now));
    anonymizer.withdraw(userRepository.findById(userId).orElseThrow(), now);
  }

  // 잠근 행에서 읽은 현재 값으로 판단한다. 이미 탈퇴한 회원은 다시 보낸 요청을 화면이 완료로 안내할 수 있게 AUTH-004 로 답한다
  private void requireActiveOwner(Long userId) {
    LockedUser user =
        userRepository
            .lockById(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.RESOURCE_NOT_FOUND));
    if (!UserStatus.ACTIVE.name().equals(user.getStatus())) {
      throw new BusinessException(AuthErrorCode.WITHDRAWN_USER);
    }
    if (!UserRole.OWNER.name().equals(user.getRole())) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
  }

  private void requireClosed(MerchantStatus status) {
    if (status == MerchantStatus.ACTIVE) {
      throw new BusinessException(
          AuthErrorCode.OWNER_MERCHANT_NOT_CLOSED,
          "가맹점 해지를 먼저 신청해 주세요. 해지 정산이 끝난 뒤 탈퇴할 수 있습니다");
    }
    if (status == MerchantStatus.CLOSING) {
      throw new BusinessException(AuthErrorCode.OWNER_MERCHANT_NOT_CLOSED);
    }
  }
}
