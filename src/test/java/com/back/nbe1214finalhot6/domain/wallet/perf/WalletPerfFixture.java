package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletOpeningService;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지갑 동시성 측정용 준비·확인 도구. 측정 클래스에 {@code @Import(WalletPerfFixture.class)} 를 붙인다.
 *
 * <p>{@code PerfFixture.wallet} 은 회원도 모의계좌도 없는 지갑을 만든다. 충전·환불·탈퇴 정산은 모의계좌까지 움직이므로, 여기서는 가입할 때와 같은
 * 순서로(회원 → 모의계좌 → 지갑) 실제 회원을 만든다. 확인용 조회는 JdbcTemplate 으로 DB 의 현재 값을 직접 읽는다.
 */
@TestComponent
@RequiredArgsConstructor
public class WalletPerfFixture {

  // 전화번호는 유니크라 겹치지 않는 값을 쓴다. 측정은 라운드마다 회원을 새로 만들고 지우지 않는다
  private static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 90_000_000L);

  private final UserRepository userRepository;
  private final WalletOpeningService walletOpeningService;
  private final WalletRepository walletRepository;
  private final WalletService walletService;
  private final JdbcTemplate jdbc;
  private final PlatformTransactionManager transactionManager;

  /** 회원과 그 회원의 지갑. */
  public record Member(Long userId, Long walletId) {}

  /** 회원·모의계좌(가입 보너스 포함)·지갑을 만들고, 데브머니 잔액을 devMoney 로 맞춘다(계좌에서 빼지 않고 지갑에 바로 넣는다). */
  public Member member(long devMoney) {
    String tag = UUID.randomUUID().toString().substring(0, 12);
    String phone = String.format("010%08d", SEQ.incrementAndGet() % 100_000_000L);
    Long userId =
        userRepository
            .save(User.create("측정회원", "perf-" + tag + "@devpay.test", phone, "pw", "pin", UserRole.USER))
            .getId();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> walletOpeningService.open(userId));
    Long walletId = walletRepository.findByUserId(userId).orElseThrow().getId();
    if (devMoney > 0) {
      walletService.credit(walletId, devMoney, WalletTransactionType.CHARGE, null);
    }
    return new Member(userId, walletId);
  }

  // ---------- 확인(불변 조건) ----------

  public long walletBalance(Long walletId) {
    return jdbc.queryForObject("select balance from wallet where id = ?", Long.class, walletId);
  }

  public long walletCashbackBalance(Long walletId) {
    return jdbc.queryForObject("select cashback_balance from wallet where id = ?", Long.class, walletId);
  }

  public String walletStatus(Long walletId) {
    return jdbc.queryForObject("select status from wallet where id = ?", String.class, walletId);
  }

  /** 지갑 원장의 부호 있는 금액 합. 데브머니 잔액과 캐시백 잔액을 따로 합한다(cashback 이 true 면 캐시백). */
  public long ledgerSum(Long walletId, boolean cashback) {
    String types =
        Arrays.stream(WalletTransactionType.values())
            .filter(t -> t.affectsCashback() == cashback)
            .map(t -> "'" + t.name() + "'")
            .collect(Collectors.joining(","));
    return jdbc.queryForObject(
        "select coalesce(sum(amount), 0) from wallet_transaction where wallet_id = ? and type in ("
            + types
            + ")",
        Long.class,
        walletId);
  }

  public long accountBalance(Long userId) {
    return jdbc.queryForObject("select balance from account where user_id = ?", Long.class, userId);
  }

  /** 계좌 원장의 부호 있는 금액 합(가입 보너스 포함). 계좌 잔액과 같아야 한다. */
  public long accountLedgerSum(Long userId) {
    return jdbc.queryForObject(
        "select coalesce(sum(t.amount), 0) from account_transaction t "
            + "join account a on a.id = t.account_id where a.user_id = ?",
        Long.class,
        userId);
  }

  public String userStatus(Long userId) {
    return jdbc.queryForObject("select status from users where id = ?", String.class, userId);
  }

  public String paymentStatus(Long paymentId) {
    return jdbc.queryForObject("select status from payment where id = ?", String.class, paymentId);
  }

  public long chargeRows(Long walletId) {
    return jdbc.queryForObject("select count(*) from charge where wallet_id = ?", Long.class, walletId);
  }

  public long ledgerLines(Long walletId, WalletTransactionType type) {
    return jdbc.queryForObject(
        "select count(*) from wallet_transaction where wallet_id = ? and type = ?",
        Long.class,
        walletId,
        type.name());
  }

  /** 지갑의 캐시백 적립 건 수(상태별). */
  public long earningCount(Long walletId, String status) {
    return jdbc.queryForObject(
        "select count(*) from cashback_earning where wallet_id = ? and status = ?",
        Long.class,
        walletId,
        status);
  }

  /** 지갑의 캐시백 적립 금액 합(상태별). */
  public long earningAmount(Long walletId, String status) {
    return jdbc.queryForObject(
        "select coalesce(sum(amount), 0) from cashback_earning where wallet_id = ? and status = ?",
        Long.class,
        walletId,
        status);
  }

  /** 그 달 월 예산에서 확보(예약)해 둔 금액. */
  public long monthlyReserved(int year, int month) {
    return jdbc.queryForObject(
        "select reserved_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        Long.class,
        year,
        month);
  }

  /** 그 해 연 예산에서 확보(예약)해 둔 금액. */
  public long annualReserved(int year) {
    return jdbc.queryForObject(
        "select reserved_amount from cashback_annual_budget where budget_year = ?", Long.class, year);
  }
}
