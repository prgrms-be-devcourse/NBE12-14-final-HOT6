package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.OwnerWithdrawalService;
import com.back.nbe1214finalhot6.domain.auth.service.PersonalDataCipher;
import com.back.nbe1214finalhot6.domain.merchant.dto.MerchantRegisterRequest;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.geocoding.Location;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantService;
import com.back.nbe1214finalhot6.domain.payment.entity.Payment;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import com.back.nbe1214finalhot6.domain.settlement.entity.DailySettlement;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.repository.MonthlySettlementRepository;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransaction;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.entity.Wallet;
import com.back.nbe1214finalhot6.domain.wallet.repository.AccountTransactionRepository;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 점주 탈퇴를 실제 보안 설정·서비스·DB 로 확인한다.
 *
 * <p>탈퇴는 커밋돼야 다음 요청에 보이므로 테스트를 트랜잭션으로 감싸지 않고, 끝나면 만든 행을 지운다.
 */
@IntegrationTest
@AutoConfigureMockMvc
class OwnerWithdrawalFlowTest {

  private static final String EMAIL = "ownerwd@devpay.com";
  private static final String PHONE = "01077771001";
  private static final String PASSWORD = "Password1!";
  private static final String PIN = "123456";

  @Autowired MockMvc mockMvc;
  @Autowired AuthService authService;
  @Autowired OwnerWithdrawalService ownerWithdrawalService;
  @Autowired MerchantService merchantService;
  @Autowired MerchantRepository merchantRepository;
  @Autowired PaymentRepository paymentRepository;
  @Autowired DailySettlementRepository dailySettlementRepository;
  @Autowired MonthlySettlementRepository monthlySettlementRepository;
  @Autowired AccountTransactionRepository accountTransactionRepository;
  @Autowired WalletRepository walletRepository;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired TransactionTemplate transactionTemplate;
  @MockitoSpyBean PersonalDataCipher cipher;

  private Long ownerId;
  private String token;

  @BeforeEach
  void signUpOwner() {
    ownerId =
        authService.signupOwner(new SignupRequest("점주", EMAIL, PASSWORD, PHONE, PIN)).id();
    token = authService.loginOwner(new LoginRequest(EMAIL, PASSWORD)).accessToken();
  }

  @AfterEach
  void cleanUp() {
    for (String table :
        new String[] {
          "payment",
          "daily_settlement",
          "monthly_settlement",
          "merchant",
          "wallet",
          "account_transaction",
          "account",
          "withdrawn_user_archive",
          "users"
        }) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("가맹점이 없는 점주는 지갑이 있든 없든 탈퇴하고, 계좌 잔액은 그대로 남는다")
  void withdrawWithoutMerchant(boolean hasWallet) throws Exception {
    jdbcTemplate.update("delete from wallet");
    if (hasWallet) {
      walletRepository.save(Wallet.create(ownerId, LocalDateTime.now()));
    }
    jdbcTemplate.update("update account set balance = 70000");
    Map<String, Object> account = jdbcTemplate.queryForMap("select * from account");

    withdraw(PIN).andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));

    assertThat(userColumn("status")).isEqualTo("WITHDRAWN");
    assertThat(userColumn("email")).isEmpty();
    assertThat(userColumn("phone")).isEmpty();
    assertThat(count("withdrawn_user_archive")).isEqualTo(1);
    assertThat(jdbcTemplate.queryForMap("select * from account")).isEqualTo(account);
    assertThat(jdbcTemplate.queryForList("select status from wallet", String.class))
        .isEqualTo(hasWallet ? List.of("WITHDRAWN") : List.of());
  }

  @Test
  @DisplayName("해지 완료 가맹점의 점주는 탈퇴하고, 계좌 거래와 가맹점·결제·정산 기록은 바뀌지 않는다")
  void withdrawWithClosedMerchant() throws Exception {
    saveMerchant("CLOSED");
    savePastRecords();
    List<List<Map<String, Object>>> records = records();

    withdraw(PIN).andExpect(status().isOk());

    assertThat(userColumn("status")).isEqualTo("WITHDRAWN");
    assertThat(records()).isEqualTo(records);
  }

  @ParameterizedTest
  @CsvSource({
    "ACTIVE, 가맹점 해지를 먼저 신청해 주세요. 해지 정산이 끝난 뒤 탈퇴할 수 있습니다",
    "CLOSING, 해지 정산이 끝난 뒤 탈퇴할 수 있습니다"
  })
  @DisplayName("영업 중이거나 해지 진행 중이면 AUTH-010 이고 아무것도 바뀌지 않는다")
  void rejectUnlessClosed(String merchantStatus, String message) throws Exception {
    saveMerchant(merchantStatus);

    withdraw(PIN)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTH-010"))
        .andExpect(jsonPath("$.message").value(message));

    assertNotWithdrawn();
  }

  @Test
  @DisplayName("PIN 이 틀리면 AUTH-005, 5번째에는 AUTH-006 이고 탈퇴되지 않는다")
  void wrongPin() throws Exception {
    for (int attempt = 1; attempt < 5; attempt++) {
      withdraw("000000")
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("AUTH-005"));
    }
    withdraw("000000")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTH-006"));
    withdraw(PIN).andExpect(jsonPath("$.code").value("AUTH-006"));

    assertNotWithdrawn();
  }

  @Test
  @DisplayName("PIN 없이 보내면 400 이고 탈퇴되지 않는다")
  void missingPin() throws Exception {
    mockMvc
        .perform(
            post("/api/owners/withdraw")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest());

    assertNotWithdrawn();
  }

  // 목적: 응답을 못 받아 다시 보낸 요청이 "탈퇴한 계정"으로 답해져, 화면이 탈퇴 완료로 안내할 수 있는지 확인한다.
  @Test
  @DisplayName("탈퇴한 뒤에는 같은 로그인 정보의 요청이 AUTH-004 로 막히고 점주 로그인도 안 된다")
  void blockedAfterWithdrawal() throws Exception {
    withdraw(PIN).andExpect(status().isOk());

    withdraw(PIN)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH-004"));
    assertError(
        () -> authService.loginOwner(new LoginRequest(EMAIL, PASSWORD)),
        AuthErrorCode.LOGIN_FAILED);
    assertError(() -> ownerWithdrawalService.withdraw(ownerId), AuthErrorCode.WITHDRAWN_USER);
  }

  @Test
  @DisplayName("점주가 아니거나 없는 회원은 탈퇴 처리하지 않는다")
  void onlyOwner() {
    Long userId =
        authService.signup(new SignupRequest("이용자", EMAIL, PASSWORD, PHONE, PIN)).id();

    assertError(() -> ownerWithdrawalService.withdraw(userId), CommonErrorCode.FORBIDDEN);
    assertError(
        () -> ownerWithdrawalService.withdraw(999_999L), CommonErrorCode.RESOURCE_NOT_FOUND);
    assertThat(count("withdrawn_user_archive")).isZero();
  }

  @Test
  @DisplayName("개인정보 보관에 실패하면 지갑까지 되돌려 탈퇴되지 않는다")
  void rollback() {
    jdbcTemplate.update("delete from wallet");
    walletRepository.save(Wallet.create(ownerId, LocalDateTime.now()));
    doThrow(new IllegalStateException("암호화 실패")).when(cipher).encrypt(anyString());

    assertThatThrownBy(() -> ownerWithdrawalService.withdraw(ownerId))
        .isInstanceOf(IllegalStateException.class);

    assertNotWithdrawn();
    assertThat(jdbcTemplate.queryForObject("select status from wallet", String.class))
        .isEqualTo("ACTIVE");
  }

  // 목적: 가맹점 등록이 점주 잠금을 먼저 잡으면, 탈퇴는 끝나기를 기다린 뒤 새로 생긴 가맹점을 보고 거절하는지 확인한다.
  @Test
  @DisplayName("등록이 먼저면 탈퇴는 기다렸다가 AUTH-010 으로 거절된다")
  void registrationFirst() throws Exception {
    CountDownLatch registered = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    CompletableFuture<Void> registration =
        CompletableFuture.runAsync(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      register();
                      registered.countDown();
                      await(finish);
                    }));
    await(registered);
    CompletableFuture<Void> withdrawal =
        CompletableFuture.runAsync(() -> ownerWithdrawalService.withdraw(ownerId));

    assertThatThrownBy(() -> withdrawal.get(500, TimeUnit.MILLISECONDS))
        .isInstanceOf(TimeoutException.class);
    finish.countDown();
    registration.get(5, TimeUnit.SECONDS);

    assertThatThrownBy(() -> withdrawal.get(5, TimeUnit.SECONDS))
        .cause()
        .isInstanceOfSatisfying(
            BusinessException.class,
            e ->
                assertThat(e.getErrorCode())
                    .isEqualTo(AuthErrorCode.OWNER_MERCHANT_NOT_CLOSED));
    assertNotWithdrawn();
  }

  // 목적: 탈퇴가 점주 잠금을 먼저 잡으면, 등록은 끝나기를 기다린 뒤 탈퇴한 점주를 보고 거절되는지 확인한다.
  @Test
  @DisplayName("탈퇴가 먼저면 가맹점 등록은 기다렸다가 거절되고 가맹점이 생기지 않는다")
  void withdrawalFirst() throws Exception {
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              locked.countDown();
              await(finish);
              return invocation.callRealMethod();
            })
        .when(cipher)
        .encrypt(anyString());
    CompletableFuture<Void> withdrawal =
        CompletableFuture.runAsync(() -> ownerWithdrawalService.withdraw(ownerId));
    await(locked);
    CompletableFuture<Void> registration = CompletableFuture.runAsync(this::register);

    assertThatThrownBy(() -> registration.get(500, TimeUnit.MILLISECONDS))
        .isInstanceOf(TimeoutException.class);
    finish.countDown();
    withdrawal.get(5, TimeUnit.SECONDS);

    assertThatThrownBy(() -> registration.get(5, TimeUnit.SECONDS))
        .cause()
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.RESOURCE_NOT_FOUND));
    assertThat(count("merchant")).isZero();
  }

  // 화면에서 오는 등록과 같은 서비스 메서드. 점주 행을 잠그고 확인한 뒤 저장한다
  private void register() {
    merchantService.registerByOwner(
        ownerId,
        new MerchantRegisterRequest("새 가게", "인천 구월로 1", null),
        new Location(37.4563, 126.7052));
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private ResultActions withdraw(String pin) throws Exception {
    return mockMvc.perform(
        post("/api/owners/withdraw")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pin\": \"%s\"}".formatted(pin)));
  }

  private void saveMerchant(String status) {
    merchantRepository.save(Merchant.create(ownerId, "가게", "인천 구월로 1", true));
    jdbcTemplate.update("update merchant set status = ?", status);
  }

  // 영업하던 때의 기록: 손님의 결제, 일 정산, 월 정산, 점주 계좌로 받은 지급
  private void savePastRecords() {
    LocalDateTime paidAt = LocalDateTime.of(2026, 10, 31, 12, 0);
    Long merchantId = jdbcTemplate.queryForObject("select id from merchant", Long.class);
    Long accountId = jdbcTemplate.queryForObject("select id from account", Long.class);
    paymentRepository.save(
        Payment.builder()
            .walletId(1L)
            .merchantId(merchantId)
            .idempotencyKey("owner-withdrawal-record")
            .amount(10_000L)
            .walletUsedAmount(10_000L)
            .cashbackUsedAmount(0L)
            .status(PaymentStatus.COMPLETED)
            .requestedAt(paidAt)
            .completedAt(paidAt)
            .build());
    dailySettlementRepository.save(
        DailySettlement.create(merchantId, paidAt.toLocalDate(), 10_000L, 0L, 0L, paidAt));
    monthlySettlementRepository.save(
        MonthlySettlement.create(merchantId, LocalDate.of(2026, 10, 1), 10_000L, paidAt));
    accountTransactionRepository.save(
        AccountTransaction.builder()
            .accountId(accountId)
            .type(AccountTransactionType.SETTLEMENT_PAYOUT)
            .amount(10_000L)
            .balanceAfter(10_000L)
            .refKey(1L)
            .createdAt(paidAt)
            .build());
    jdbcTemplate.update("update account set balance = 10000");
  }

  private List<List<Map<String, Object>>> records() {
    return Stream.of(
            "account",
            "account_transaction",
            "merchant",
            "payment",
            "daily_settlement",
            "monthly_settlement")
        .map(table -> jdbcTemplate.queryForList("select * from " + table + " order by id"))
        .toList();
  }

  private void assertNotWithdrawn() {
    assertThat(userColumn("status")).isEqualTo("ACTIVE");
    assertThat(userColumn("email")).isEqualTo(EMAIL);
    assertThat(count("withdrawn_user_archive")).isZero();
  }

  private String userColumn(String column) {
    return jdbcTemplate.queryForObject(
        "select " + column + " from users where id = ?", String.class, ownerId);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class);
  }

  private void assertError(Runnable action, ErrorCode expected) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(expected));
  }
}
