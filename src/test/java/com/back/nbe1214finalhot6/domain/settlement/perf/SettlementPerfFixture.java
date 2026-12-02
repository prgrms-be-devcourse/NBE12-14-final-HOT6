package com.back.nbe1214finalhot6.domain.settlement.perf;

import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.qr.dto.QrCreateRequest;
import com.back.nbe1214finalhot6.domain.qr.service.QrService;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.entity.Wallet;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.repository.AccountRepository;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 정산 측정용 준비·확인 도구. 사용하는 측정 클래스에 {@code @Import(SettlementPerfFixture.class)} 를 붙인다.
 *
 * <p>결제와 취소는 실제 결제 서비스로 만든다. 정산은 결제의 완료·취소 시각으로 날짜를 가르므로 테스트 시계를 그날 오전 9시로 옮겨 놓고 만든 뒤, 정산이 허용되도록 다음 날로
 * 옮긴다(정산은 오늘 이전 날짜만 할 수 있다). 라운드마다 결제·정산이 없는 새 날짜를 쓰므로 앞 라운드의 데이터와 섞이지 않는다.
 *
 * <p>가맹점은 캐시백 적립 대상이 아니게 만든다. 이 측정은 정산이 대상이라 결제가 캐시백 예산·정책에 기대지 않게 하려는 것이다.
 */
@TestComponent
@RequiredArgsConstructor
public class SettlementPerfFixture {

  private static final LocalDate BASE_DATE = LocalDate.of(2026, 11, 18);
  private static final AtomicInteger DAY_OFFSET = new AtomicInteger();
  private static final YearMonth BASE_MONTH = YearMonth.of(2026, 11);
  private static final AtomicInteger MONTH_OFFSET = new AtomicInteger();
  private static final AtomicLong OWNER_SEQ =
      new AtomicLong(6_000_000_000_000L + System.nanoTime() % 1_000_000_000L);
  private static final AtomicLong WALLET_USER_SEQ =
      new AtomicLong(7_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  private final MerchantRepository merchantRepository;
  private final WalletRepository walletRepository;
  private final WalletService walletService;
  private final QrService qrService;
  private final PaymentFacade paymentFacade;
  private final PaymentCancelService cancelService;
  private final AccountRepository accountRepository;
  private final DailySettlementService dailySettlementService;
  private final JdbcTemplate jdbc;
  private final MutableClock clock;

  /** 가맹점 한 곳이 정산에서 기대하는 값. */
  public record Expected(long paymentTotal, long cancelTotal) {

    long netSales() {
      return paymentTotal - cancelTotal;
    }
  }

  /** 준비한 하루치 데이터와 정산 결과의 기대값. */
  public record Plan(LocalDate date, Map<Long, Expected> expected) {

    /** 정산 결과가 기대값과 가맹점 수까지 같은지. 이월은 없는 상황이라 이월 값도 0 이어야 한다. */
    public boolean matches(List<Row> rows) {
      if (rows.size() != expected.size()) {
        return false;
      }
      for (Row row : rows) {
        Expected e = expected.get(row.merchantId());
        boolean ok =
            e != null
                && row.paymentTotal() == e.paymentTotal()
                && row.cancelTotal() == e.cancelTotal()
                && row.netSales() == e.netSales()
                && row.carryIn() == 0
                && row.confirmedAmount() == e.netSales()
                && row.carryOut() == 0;
        if (!ok) {
          return false;
        }
      }
      return true;
    }
  }

  /** 일 정산 한 줄(DB 현재 값). */
  public record Row(
      long merchantId,
      long paymentTotal,
      long cancelTotal,
      long netSales,
      long carryIn,
      long confirmedAmount,
      long carryOut) {}

  /**
   * 하루치 결제·취소를 만들고 시계를 다음 날 오전 9시로 옮긴다.
   *
   * <p>가맹점 m(1부터) 마다 {@code 10,000 × m} 원 단위로 1배·2배·3배 결제 3건을 만들고, 첫 결제 1건을 취소한다. 그래서 매출은 {@code 60,000 × m}, 취소는
   * {@code 10,000 × m}, 정산 대상은 {@code 50,000 × m} 이다.
   */
  public Plan prepareDay(int merchants) {
    LocalDate date = freshDate(false);
    clock.set(date.atTime(9, 0).atZone(clock.getZone()).toInstant());

    Map<Long, Expected> expected = new LinkedHashMap<>();
    for (int m = 1; m <= merchants; m++) {
      Long merchantId = newMerchant(null, m);
      expected.put(merchantId, sellAndCancel(merchantId, m));
    }

    clock.set(date.plusDays(1).atTime(9, 0).atZone(clock.getZone()).toInstant());
    return new Plan(date, expected);
  }

  /** 월 정산 지급을 받을 점주 한 명과 그 점주의 월 지급 기대액. */
  public record Payee(Long ownerId, long payout) {}

  /**
   * 준비한 한 달치 데이터와 월 정산 결과의 기대값. 가맹점마다 점주 계좌가 따로 있고, {@code accountless} 는 계좌를 일부러 만들지 않은 점주다.
   */
  public record MonthPlan(YearMonth month, Map<Long, Payee> payees, List<Long> accountless) {

    /** 월 정산 줄이 가맹점 수만큼이고 지급액이 기대값과 같은지. */
    public boolean matches(List<MonthlyRow> rows) {
      if (rows.size() != payees.size()) {
        return false;
      }
      for (MonthlyRow row : rows) {
        Payee payee = payees.get(row.merchantId());
        if (payee == null || row.payoutAmount() != payee.payout()) {
          return false;
        }
      }
      return true;
    }
  }

  /** 월 정산 한 줄(DB 현재 값). */
  public record MonthlyRow(long merchantId, long payoutAmount, String status) {}

  /**
   * 한 달치 일 정산을 만들고 시계를 다음 달 1일 오전 9시로 옮긴다. 월 정산은 지난달만 만들 수 있어서다.
   *
   * <p>그 달 15일에 {@link #prepareDay} 와 같은 결제·취소를 만든 뒤 일 정산을 한 번 돌린다. 가맹점마다 점주와 빈 모의계좌를 따로 만들어, 지급이 몇 번 반영됐는지
   * 계좌 잔액으로 확인한다. 월 정산은 모든 가맹점의 그 달 일 정산을 합치므로, 결제·정산이 없는 새 달을 쓴다.
   */
  public MonthPlan prepareMonth(int merchants) {
    return prepareMonth(merchants, 0);
  }

  /** 뒤쪽 {@code withoutAccount} 곳의 점주는 계좌를 만들지 않는다. 지급이 실패하는 가맹점을 흉내 낸다. */
  public MonthPlan prepareMonth(int merchants, int withoutAccount) {
    YearMonth month = freshMonth();
    LocalDate date = month.atDay(15);
    clock.set(date.atTime(9, 0).atZone(clock.getZone()).toInstant());

    Map<Long, Payee> payees = new LinkedHashMap<>();
    List<Long> accountless = new ArrayList<>();
    for (int m = 1; m <= merchants; m++) {
      Long ownerId = OWNER_SEQ.incrementAndGet();
      if (m > merchants - withoutAccount) {
        accountless.add(ownerId);
      } else {
        openAccount(ownerId);
      }
      Long merchantId = newMerchant(ownerId, m);
      Expected expected = sellAndCancel(merchantId, m);
      payees.put(merchantId, new Payee(ownerId, expected.netSales()));
    }

    clock.set(date.plusDays(1).atTime(9, 0).atZone(clock.getZone()).toInstant());
    SettlementRunResult daily = dailySettlementService.settle(date);
    if (daily.created() != merchants || daily.failed() != 0) {
      throw new IllegalStateException("준비용 일 정산이 기대와 다릅니다: " + daily);
    }

    clock.set(month.plusMonths(1).atDay(1).atTime(9, 0).atZone(clock.getZone()).toInstant());
    return new MonthPlan(month, payees, accountless);
  }

  /** 점주의 빈 모의계좌를 만든다. */
  public void openAccount(Long ownerId) {
    accountRepository.save(Account.createEmpty(ownerId, LocalDateTime.now(clock)));
  }

  /** 그달 가맹점별 월 정산 줄(DB 현재 값). */
  public List<MonthlyRow> monthlySettlements(YearMonth month) {
    return jdbc.query(
        "select merchant_id, payout_amount, status from monthly_settlement"
            + " where settlement_month = ? order by merchant_id",
        (rs, i) -> new MonthlyRow(rs.getLong(1), rs.getLong(2), rs.getString(3)),
        month.atDay(1));
  }

  /** 점주 모의계좌 잔액(DB 현재 값). 가입 보너스가 없는 빈 계좌에서 시작하므로 받은 지급액과 같아야 한다. */
  public long accountBalance(Long ownerId) {
    return jdbc.queryForObject("select balance from account where user_id = ?", Long.class, ownerId);
  }

  /** 점주 계좌 원장의 월 정산 지급 줄 수. 지급이 한 번만 반영됐으면 1 이다. */
  public long payoutLines(Long ownerId) {
    return jdbc.queryForObject(
        "select count(*) from account_transaction t join account a on a.id = t.account_id"
            + " where a.user_id = ? and t.type = 'SETTLEMENT_PAYOUT'",
        Long.class,
        ownerId);
  }

  public Long newOwnerId() {
    return OWNER_SEQ.incrementAndGet();
  }

  /** 취소할 수 있는 결제(아직 완료 상태인 것 중 가장 먼저 만든 것). */
  public record CancelTarget(long paymentId, long amount) {}

  public CancelTarget nextCancelable(Long merchantId) {
    return jdbc.queryForObject(
        "select id, amount from payment where merchant_id = ? and status = 'COMPLETED'"
            + " order by id limit 1",
        (rs, i) -> new CancelTarget(rs.getLong(1), rs.getLong(2)),
        merchantId);
  }

  /** 완료 상태 결제의 건수와 금액 합(DB 현재 값). */
  public record Completed(long count, long total) {}

  public Completed completedPayments(Long merchantId) {
    return jdbc.queryForObject(
        "select count(*), coalesce(sum(amount), 0) from payment"
            + " where merchant_id = ? and status = 'COMPLETED'",
        (rs, i) -> new Completed(rs.getLong(1), rs.getLong(2)),
        merchantId);
  }

  /** 시계를 그 시각으로 옮긴다. 시각을 직접 정해야 하는 경계 상황용이다. */
  public void at(LocalDateTime time) {
    clock.set(time.atZone(clock.getZone()).toInstant());
  }

  /**
   * 해지 기록과 차감 기록을 지우고 가맹점을 영업 중으로 되돌린다. 해지 대사(11번)는 해지 완료 가맹점을 기준일과 상관없이 모두 보므로, 일부러 청산되지 않은 돈을 만든 측정이 이후
   * 대사를 오염시키지 않게 할 때 쓴다.
   */
  public void undoClosure(Long merchantId) {
    jdbc.update("delete from merchant_closure_deduction where merchant_id = ?", merchantId);
    jdbc.update("delete from merchant_closure where merchant_id = ?", merchantId);
    jdbc.update("update merchant set status = 'ACTIVE' where id = ?", merchantId);
  }

  public String merchantStatus(Long merchantId) {
    return jdbc.queryForObject("select status from merchant where id = ?", String.class, merchantId);
  }

  public Long newMerchant(Long ownerId, int m) {
    return merchantRepository.save(Merchant.create(ownerId, "정산측정가맹점" + m, "서울", false)).getId();
  }

  /** 가맹점 m번에게 {@code 10,000 × m} 원 단위 결제 3건(1·2·3배)을 만들고 첫 결제를 취소한다. */
  private Expected sellAndCancel(Long merchantId, int m) {
    long unit = 10_000L * m;
    List<Long> paymentIds = new ArrayList<>();
    for (int multiple = 1; multiple <= 3; multiple++) {
      paymentIds.add(pay(merchantId, unit * multiple).paymentId());
    }
    cancelService.cancel(merchantId, paymentIds.get(0));
    return new Expected(unit * 6, unit);
  }

  // 10번 대사가 보는 달: 기준일 다음 날의 전달. 말일이 기준일이면 그 달이다
  private boolean checkedMonthIsEmpty(LocalDate date) {
    YearMonth month = YearMonth.from(date.plusDays(1)).minusMonths(1);
    // 말일이면 대사가 보는 달에 이번 라운드가 만드는 일 정산이 들어가므로 쓸 수 없다
    if (month.equals(YearMonth.from(date))) {
      return false;
    }
    Long daily =
        jdbc.queryForObject(
            "select count(*) from daily_settlement where settlement_date >= ? and settlement_date <= ?",
            Long.class,
            month.atDay(1),
            month.atEndOfMonth());
    return daily == 0;
  }

  /** 결제·일 정산·월 정산이 모두 없는 달. 이전 실행이 남긴 데이터와 겹치지 않게 비어 있는 달을 찾는다. */
  private YearMonth freshMonth() {
    while (true) {
      YearMonth month = BASE_MONTH.plusMonths(MONTH_OFFSET.getAndIncrement());
      LocalDateTime start = month.atDay(1).atStartOfDay();
      LocalDateTime end = month.plusMonths(1).atDay(1).atStartOfDay();
      Long payments =
          jdbc.queryForObject(
              "select count(*) from payment where (completed_at >= ? and completed_at < ?)"
                  + " or (canceled_at >= ? and canceled_at < ?)",
              Long.class,
              start,
              end,
              start,
              end);
      Long daily =
          jdbc.queryForObject(
              "select count(*) from daily_settlement where settlement_date >= ? and settlement_date < ?",
              Long.class,
              month.atDay(1),
              month.plusMonths(1).atDay(1));
      Long monthly =
          jdbc.queryForObject(
              "select count(*) from monthly_settlement where settlement_month = ?",
              Long.class,
              month.atDay(1));
      if (payments == 0 && daily == 0 && monthly == 0) {
        return month;
      }
    }
  }

  /** 그날 가맹점별 일 정산 줄(DB 현재 값). */
  public List<Row> settlements(LocalDate date) {
    return jdbc.query(
        "select merchant_id, payment_total, cancel_total, net_sales, carry_in, confirmed_amount, carry_out"
            + " from daily_settlement where settlement_date = ? order by merchant_id",
        (rs, i) ->
            new Row(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getLong(5),
                rs.getLong(6),
                rs.getLong(7)),
        date);
  }

  /** 결제 한 건을 호출할 준비. 지갑에 금액만큼 충전해 두고 QR 을 만든다. 결제 요청은 {@link #request} 로 만든다. */
  public record PayTicket(Long walletId, String qrToken) {}

  /** 완료된 결제와 그 지갑. */
  public record Paid(Long paymentId, Long walletId) {}

  public PayTicket ticket(Long merchantId, long amount) {
    Long walletId =
        walletRepository
            .save(Wallet.create(WALLET_USER_SEQ.incrementAndGet(), LocalDateTime.now(clock)))
            .getId();
    walletService.credit(walletId, amount, WalletTransactionType.CHARGE, null);
    String token = qrService.createDynamic(merchantId, new QrCreateRequest(amount)).token();
    return new PayTicket(walletId, token);
  }

  public PaymentRequest request(PayTicket ticket) {
    return new PaymentRequest(ticket.walletId(), ticket.qrToken(), 0L);
  }

  /** 준비하고 바로 결제까지 끝낸다(측정 밖 준비용). */
  public Paid pay(Long merchantId, long amount) {
    PayTicket ticket = ticket(merchantId, amount);
    PaymentResponse response =
        paymentFacade.pay(UUID.randomUUID().toString(), request(ticket));
    if (response.status() != PaymentStatus.COMPLETED) {
      throw new IllegalStateException("준비용 결제가 완료되지 않았습니다: " + response.status());
    }
    return new Paid(response.paymentId(), ticket.walletId());
  }

  /**
   * 결제·취소·정산이 없는 새 날짜를 골라 시계를 그날 오전 9시로 옮긴다. 대사를 돌릴 날짜용이다.
   *
   * <p>10번 대사(월 지급)는 기준일까지 끝난 가장 최근 달의 일 정산마다 월 정산 건이 있는지 본다. 이 시나리오는 월 정산을 돌리지 않으므로, 그 달에 일 정산이 남아 있는 날짜는
   * 건너뛴다(없으면 대사 대상이 비어 일치로 나온다).
   */
  public LocalDate startDay() {
    LocalDate date = freshDate(true);
    clock.set(date.atTime(9, 0).atZone(clock.getZone()).toInstant());
    return date;
  }

  /** 시계를 다음 날 오전 9시로 옮긴다. 정산·대사는 오늘 이전 날짜만 할 수 있다. */
  public void moveToNextDay(LocalDate date) {
    clock.set(date.plusDays(1).atTime(9, 0).atZone(clock.getZone()).toInstant());
  }

  /** 지갑의 데브머니 잔액(DB 현재 값). */
  public long balance(Long walletId) {
    return jdbc.queryForObject("select balance from wallet where id = ?", Long.class, walletId);
  }

  /**
   * 결제·취소·정산이 모두 없는 날짜. 이전 실행이 남긴 데이터와 겹치지 않게 비어 있는 날을 찾는다.
   *
   * @param reconcilable true 면 10번 대사가 볼 달(기준일까지 끝난 가장 최근 달)에 일 정산이 없는 날짜만 고른다
   */
  private LocalDate freshDate(boolean reconcilable) {
    while (true) {
      LocalDate date = BASE_DATE.plusDays(DAY_OFFSET.getAndIncrement());
      LocalDateTime start = date.atStartOfDay();
      LocalDateTime end = date.plusDays(1).atStartOfDay();
      Long payments =
          jdbc.queryForObject(
              "select count(*) from payment where (completed_at >= ? and completed_at < ?)"
                  + " or (canceled_at >= ? and canceled_at < ?)",
              Long.class,
              start,
              end,
              start,
              end);
      Long settlements =
          jdbc.queryForObject(
              "select count(*) from daily_settlement where settlement_date = ?", Long.class, date);
      if (payments == 0 && settlements == 0 && (!reconcilable || checkedMonthIsEmpty(date))) {
        return date;
      }
    }
  }
}
