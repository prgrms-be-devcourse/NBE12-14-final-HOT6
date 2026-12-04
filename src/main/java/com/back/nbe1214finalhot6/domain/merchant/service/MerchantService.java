package com.back.nbe1214finalhot6.domain.merchant.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.PageResponse;
import com.back.nbe1214finalhot6.domain.auth.service.UserRoleService;
import com.back.nbe1214finalhot6.domain.merchant.dto.MerchantRegisterRequest;
import com.back.nbe1214finalhot6.domain.merchant.dto.MerchantRegisterResponse;
import com.back.nbe1214finalhot6.domain.merchant.dto.MerchantResponse;
import com.back.nbe1214finalhot6.domain.merchant.dto.MerchantUpdateRequest;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.exception.MerchantErrorCode;
import com.back.nbe1214finalhot6.domain.merchant.geocoding.Location;
import com.back.nbe1214finalhot6.domain.merchant.geocoding.LocationChange;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import java.time.LocalDate;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MerchantService {

  private static final int MAX_PAGE_SIZE = 50;

  private final MerchantRepository merchantRepository;
  private final UserRoleService userRoleService;
  private final MerchantClosureRepository closureRepository;

  /** 이미 가맹점이 있으면 MER-002 로 거절한다. 외부 호출(주소 변환) 전에 빨리 거르는 용도이고, 동시 요청은 {@link #register} 의 확인과 유니크 제약이 막는다. */
  @Transactional(readOnly = true)
  public void assertNotRegistered(Long ownerId) {
    if (merchantRepository.existsByOwnerId(ownerId)) {
      throw new BusinessException(MerchantErrorCode.MERCHANT_ALREADY_REGISTERED);
    }
  }

  /**
   * 점주 회원 행을 잠근 채 활동 중인 점주인지 확인한 뒤 가맹점을 등록한다. 탈퇴와 등록이 동시에 와도 한쪽이 끝난 뒤 바뀐 상태로 처리되어, 탈퇴한 점주에게 가맹점이 생기지 않는다.
   *
   * <p>잠금은 이 트랜잭션이 끝날 때까지 유지된다. 탈퇴한 회원은 COM-009, 점주가 아니면 COM-008 이다.
   */
  @Transactional
  public MerchantRegisterResponse registerByOwner(
      Long ownerId, MerchantRegisterRequest request, Location location) {
    userRoleService.lockActiveOwner(ownerId);
    return register(ownerId, request, location);
  }

  /**
   * 점주(ownerId)의 가맹점을 등록한다. 점주 한 명당 하나만 등록할 수 있다.
   *
   * <p>미리 확인해서 MER-002 로 거절하고, 동시에 두 번 눌러 둘 다 확인을 통과해도 DB 유일 제약이 막아서 같은 MER-002 로 응답한다. 점주 계정 확인은 하지 않으므로 화면에서 오는 등록은 {@link
   * #registerByOwner} 를 쓴다.
   *
   * @param location 주소를 변환한 좌표. 알 수 없으면 null
   */
  @Transactional
  public MerchantRegisterResponse register(
      Long ownerId, MerchantRegisterRequest request, Location location) {
    if (merchantRepository.existsByOwnerId(ownerId)) {
      throw new BusinessException(MerchantErrorCode.MERCHANT_ALREADY_REGISTERED);
    }

    Merchant merchant;
    try {
      // 제약 위반을 이 자리에서 잡으려고 바로 반영한다
      merchant =
          merchantRepository.saveAndFlush(
              Merchant.create(
                  ownerId,
                  request.name(),
                  request.address(),
                  request.resolveCashbackEligible(),
                  location));
    } catch (DataIntegrityViolationException e) {
      if (isOwnerUniqueViolation(e)) {
        throw new BusinessException(MerchantErrorCode.MERCHANT_ALREADY_REGISTERED);
      }
      throw e;
    }

    return MerchantRegisterResponse.from(merchant);
  }

  // 점주당 하나 제약을 어긴 것인지(다른 제약 위반은 그대로 던진다). 에러 메시지 글자가 아니라 DB 가 알려 준 제약 이름으로 판단한다
  private boolean isOwnerUniqueViolation(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof ConstraintViolationException violation
          && Merchant.OWNER_UNIQUE.equalsIgnoreCase(violation.getConstraintName())) {
        return true;
      }
    }
    return false;
  }

  // 결제 도메인이 적립 대상 가맹점인지 확인할 때 사용 (엔티티를 내보내지 않음)
  @Transactional(readOnly = true)
  public boolean isCashbackEligible(Long merchantId) {
    return merchantRepository
        .findById(merchantId)
        .orElseThrow(() -> new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND))
        .isCashbackEligible();
  }

  /**
   * 지갑 주인(이용자)이 이 가맹점의 점주 본인인지 확인한다. 이용자·점주 계정은 따로지만 같은 사람은 같은 전화번호를 쓴다고 보고 전화번호로
   * 비교한다(#301). 본인 가맹점 결제는 캐시백을 적립하지 않으려고 결제와 적립 미리보기가 부른다. 둘 다 지갑 번호를 갖고 있어 지갑으로 받는다.
   *
   * <p>다른 전화번호로 만든 계정은 구분하지 못한다(본인인증 값이 없음).
   */
  @Transactional(readOnly = true)
  public boolean isOwnedBySamePerson(Long merchantId, Long walletId) {
    return merchantRepository.isOwnedBySamePerson(merchantId, walletId);
  }

  /**
   * 영업 중인 가맹점인지 확인한다. 해지 신청 뒤(CLOSING)와 해지 뒤(CLOSED)에는 결제와 QR 을 막으려고 다른 도메인이 부른다.
   *
   * @throws BusinessException 없으면 MER-001, 해지 진행 중이면 MER-003, 해지됐으면 MER-004
   */
  @Transactional(readOnly = true)
  public void assertActive(Long merchantId) {
    MerchantStatus status =
        merchantRepository
            .findStatusById(merchantId)
            .orElseThrow(() -> new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND));
    MerchantStatusGuard.assertActive(status);
  }

  /**
   * 해지 신청일까지만 결제를 완료할 수 있다. 신청일 뒤에 완료되는 결제는 해지 정산에 들어가지 못하므로 막는다.
   *
   * @throws BusinessException 해지 진행 중이면 MER-003, 해지됐으면 MER-004
   */
  @Transactional(readOnly = true)
  public void assertCompletableOn(Long merchantId, LocalDate completionDate) {
    boolean afterClosureDate =
        closureRepository
            .findByMerchantId(merchantId)
            .map(closure -> completionDate.isAfter(closure.getRequestedAt().toLocalDate()))
            .orElse(false);
    if (afterClosureDate) {
      assertActive(merchantId);
    }
  }

  /** 점주의 가맹점 상태. 가맹점이 없으면 비어 있다. 점주 탈퇴 가능 여부를 정하는 쪽(회원)이 쓴다. */
  @Transactional(readOnly = true)
  public Optional<MerchantStatus> findStatusByOwner(Long ownerId) {
    return merchantRepository.findStatusByOwnerId(ownerId);
  }

  @Transactional(readOnly = true)
  public MerchantResponse get(Long merchantId) {
    return merchantRepository
        .findById(merchantId)
        .map(MerchantResponse::from)
        .orElseThrow(() -> new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND));
  }

  /** 이름·주소와 좌표를 고친다. 좌표는 {@code locationChange} 가 정한다(유지, 새 값, 비우기). */
  /**
   * 증빙을 제출해 적립 대상으로 바꾼다. 이미 적립 대상이면 같은 결과를 돌려준다. 해지 신청·완료 가맹점은 MER-003, MER-004 로 거절한다.
   *
   * <p>제출한 뒤의 결제부터 적용된다. 결제가 끝날 때 가맹점의 현재 값을 읽으므로 이미 끝난 결제는 바뀌지 않는다.
   */
  @Transactional
  public MerchantResponse submitRevenueProof(Long merchantId) {
    Merchant merchant =
        merchantRepository
            .findById(merchantId)
            .orElseThrow(() -> new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND));
    MerchantStatusGuard.assertActive(merchant.getStatus());
    merchant.approveCashback();
    return MerchantResponse.from(merchant);
  }

  @Transactional
  public MerchantResponse update(
      Long merchantId, MerchantUpdateRequest request, LocationChange locationChange) {
    Merchant merchant =
        merchantRepository
            .findById(merchantId)
            .orElseThrow(() -> new BusinessException(MerchantErrorCode.MERCHANT_NOT_FOUND));

    merchant.update(request.name(), request.address());
    // 변환하는 사이에 주소가 바뀌었으면 옛 주소의 좌표를 저장하지 않는다
    if (locationChange.appliesTo(merchant.getAddress())) {
      merchant.updateLocation(locationChange.location());
    }

    return MerchantResponse.from(merchant);
  }

  @Transactional(readOnly = true)
  public PageResponse<MerchantResponse> search(String name, int page, int size) {
    Pageable pageable =
        PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE), Sort.by("name", "id"));

    return PageResponse.from(
        merchantRepository
            .findByStatusAndNameContainingIgnoreCase(MerchantStatus.ACTIVE, name.strip(), pageable)
            .map(MerchantResponse::from));
  }
}
