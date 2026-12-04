package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupResponse;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletOpeningService;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

  // 없는 이메일로 로그인해도 비밀번호 비교를 한 번 하도록 쓰는 BCrypt 해시(평문은 아무 값이나 해당 없음).
  // 비교 시간이 같아야 응답 속도로 가입 여부를 알아내지 못한다.
  private static final String DUMMY_PASSWORD_HASH =
      "$2y$10$mPWVWlLpLgssl1EggKaYk.DpDfaw2noVJOG01Bjc6s/v4RKIUtb.C";

  // 이용자 가입에서 이메일·전화번호가 겹치면 안 되는 계정 종류. 점주 계정과는 같은 값을 써도 된다.
  // 운영자의 이메일·전화번호는 로그인 대상이 섞이지 않게 계속 막는다
  private static final Set<UserRole> USER_SIGNUP_BLOCKING_ROLES =
      Collections.unmodifiableSet(EnumSet.of(UserRole.USER, UserRole.ADMIN));

  // 점주 가입에서 이메일·전화번호가 겹치면 안 되는 계정 종류. 이용자 계정과는 같은 값을 써도 된다
  private static final Set<UserRole> OWNER_SIGNUP_BLOCKING_ROLES =
      Collections.unmodifiableSet(EnumSet.of(UserRole.OWNER, UserRole.ADMIN));

  // 로그인 API 마다 받는 계정 종류. 같은 이메일의 이용자 계정과 점주 계정은 어느 API 로 로그인하는지로 구분한다
  private static final Set<UserRole> USER_LOGIN_ROLES =
      Collections.unmodifiableSet(EnumSet.of(UserRole.USER, UserRole.ADMIN));
  private static final Set<UserRole> OWNER_LOGIN_ROLES =
      Collections.unmodifiableSet(EnumSet.of(UserRole.OWNER));

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final WalletOpeningService walletOpeningService;
  private final JwtProvider jwtProvider;
  private final RejoinRestriction rejoinRestriction;

  @Transactional
  public SignupResponse signup(SignupRequest request) {
    User saved = saveNewUser(request, UserRole.USER, USER_SIGNUP_BLOCKING_ROLES);

    // 같은 트랜잭션에서 모의계좌·가입 보너스 원장·지갑 생성. 하나라도 실패하면 회원 저장까지 롤백됨
    walletOpeningService.open(saved.getId());

    return SignupResponse.from(saved);
  }

  /** 점주(OWNER)로 가입한다. 잔액 0원인 개인 모의계좌와 지갑을 만든다. 점주는 지갑 기능을 쓸 수 없다. */
  @Transactional
  public SignupResponse signupOwner(SignupRequest request) {
    User saved = saveNewUser(request, UserRole.OWNER, OWNER_SIGNUP_BLOCKING_ROLES);

    // 계좌나 지갑 생성이 실패하면 회원 저장까지 롤백됨
    walletOpeningService.openOwner(saved.getId());

    return SignupResponse.from(saved);
  }

  /** 그 종류의 가입에 쓸 수 있는 이메일인지 확인한다. 쓰는 중이면 AUTH-001. 가입할 때 다시 확인한다. */
  void requireEmailAvailable(String email, UserRole role) {
    Set<UserRole> blockingRoles =
        role == UserRole.OWNER ? OWNER_SIGNUP_BLOCKING_ROLES : USER_SIGNUP_BLOCKING_ROLES;
    if (userRepository.existsByRoleInAndEmailAndStatus(blockingRoles, email, UserStatus.ACTIVE)) {
      throw new BusinessException(AuthErrorCode.DUPLICATE_EMAIL);
    }
  }

  // 중복과 재가입 제한을 확인하고 비밀번호·PIN 을 암호화해 저장한다. 호출한 가입의 트랜잭션 안에서 실행된다
  private User saveNewUser(SignupRequest request, UserRole role, Set<UserRole> blockingRoles) {
    // 이메일 중복이면 예외
    if (userRepository.existsByRoleInAndEmailAndStatus(
        blockingRoles, request.email(), UserStatus.ACTIVE)) {
      throw new BusinessException(AuthErrorCode.DUPLICATE_EMAIL);
    }
    // 전화번호 중복이면 예외
    if (userRepository.existsByRoleInAndPhoneAndStatus(
        blockingRoles, request.phone(), UserStatus.ACTIVE)) {
      throw new BusinessException(AuthErrorCode.DUPLICATE_PHONE);
    }
    // 탈퇴한 지 얼마 안 됐으면 예외. 활동 중인 계정을 먼저 확인해야, 두 확인 사이에 탈퇴가 끝나도 여기서 걸린다
    rejoinRestriction.check(blockingRoles, request.email(), request.phone());
    // 암호화
    String passwordHash = passwordEncoder.encode(request.password());
    String pinHash = passwordEncoder.encode(request.pin());

    User user =
        User.create(request.name(), request.email(), request.phone(), passwordHash, pinHash, role);

    return saveOrThrowDuplicate(user);
  }

  /** 이용자·운영자 로그인. 점주 계정은 받지 않는다. */
  public LoginResponse login(LoginRequest request) {
    return authenticate(request, USER_LOGIN_ROLES);
  }

  /** 점주 로그인. 점주 계정만 받는다. */
  public LoginResponse loginOwner(LoginRequest request) {
    return authenticate(request, OWNER_LOGIN_ROLES);
  }

  private LoginResponse authenticate(LoginRequest request, Set<UserRole> roles) {
    User user = authenticateAccount(request, roles);

    String accessToken = jwtProvider.createAccessToken(user.getId(), user.getRole());
    return LoginResponse.bearer(accessToken, jwtProvider.accessTokenExpiresInSeconds());
  }

  /**
   * 이메일·비밀번호가 맞는, 주어진 종류의 활동 중인 계정. 없으면 AUTH-003 이다. 로그인과 간편비밀번호 재설정의 본인 확인이 함께 쓴다.
   *
   * <p>트랜잭션을 두지 않는다. 조회한 뒤에 하는 BCrypt 비교(느림) 동안 DB 연결을 잡고 있지 않기 위해서다.
   */
  User authenticateAccount(LoginRequest request, Set<UserRole> roles) {
    // 받지 않는 종류의 계정과 탈퇴한 계정은 없는 계정과 똑같이 처리한다
    List<User> accounts =
        userRepository.findAllByEmail(request.email()).stream()
            .filter(account -> roles.contains(account.getRole()))
            .filter(account -> account.getStatus() == UserStatus.ACTIVE)
            .toList();
    User user = findByPassword(accounts, request.password());

    // 이메일 없음과 비밀번호 불일치는 같은 에러로 거절한다(어느 쪽인지 알려 주지 않는다)
    if (user == null) {
      throw new BusinessException(AuthErrorCode.LOGIN_FAILED);
    }
    return user;
  }

  // 비밀번호가 맞는 계정을 찾는다
  private User findByPassword(List<User> accounts, String rawPassword) {
    // 회원이 없어도 비밀번호 비교는 한다(응답 시간 차이 방지)
    if (accounts.isEmpty()) {
      passwordEncoder.matches(rawPassword, DUMMY_PASSWORD_HASH);
      return null;
    }
    return accounts.stream()
        .filter(user -> passwordEncoder.matches(rawPassword, user.getPasswordHash()))
        .findFirst()
        .orElse(null);
  }

  // 동시 가입으로 위의 중복 확인을 함께 통과한 요청은 DB unique 제약이 막는다. 이를 중복 에러로 바꾼다.
  // 예외가 나면 이 트랜잭션은 롤백되므로 여기서 다시 조회하지 않고 제약 이름으로 구분한다.
  private User saveOrThrowDuplicate(User user) {
    try {
      // 저장 즉시 flush 해서 unique 위반이 이 try 안에서 나도록 한다(ID 생성 방식에 기대지 않음)
      return userRepository.saveAndFlush(user);
    } catch (DataIntegrityViolationException e) {
      String constraint = constraintName(e);
      // 위의 사전 확인과 같은 에러를 던지는 것은 의도한 중복이다. 사전 확인은 순차 요청을, 여기는 동시 요청을 거른다.
      if (constraint.contains("email")) {
        throw new BusinessException(AuthErrorCode.DUPLICATE_EMAIL);
      }
      if (constraint.contains("phone")) {
        throw new BusinessException(AuthErrorCode.DUPLICATE_PHONE);
      }
      throw e; // 이메일·전화번호 제약이 아니면 중복이라고 단정하지 않고 그대로
    }
  }

  private String constraintName(DataIntegrityViolationException e) {
    if (e.getCause() instanceof ConstraintViolationException cause
        && cause.getConstraintName() != null) {
      return cause.getConstraintName().toLowerCase(Locale.ROOT);
    }
    return "";
  }
}
