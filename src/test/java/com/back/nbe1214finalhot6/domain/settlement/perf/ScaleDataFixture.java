package com.back.nbe1214finalhot6.domain.settlement.perf;

import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Expected;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture.Plan;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 규모 측정용 대량 데이터 준비 도구. 결제 행만 서버 쪽 SQL 로 한 번에 넣는다.
 *
 * <p>일 정산·월 지급은 결제 테이블만 읽으므로 결제 행만 있으면 된다. 지갑·원장은 만들지 않아서 대사 11종은 일치하지 않는다. 넣은 행은 {@link #cleanUp} 으로 지운다.
 *
 * <p>{@code g} 번째 결제: 금액 {@code 1,000 + (g % 7) × 500}, 가맹점은 목록을 돌아가며, {@code g % 5 == 0} 이면 같은 날 취소됨.
 */
@TestComponent
@RequiredArgsConstructor
public class ScaleDataFixture {

  private static final int SECONDS_IN_DAY = 80_000;
  private static final YearMonth BASE_MONTH = YearMonth.of(2040, 1);
  private static final AtomicInteger MONTH_OFFSET = new AtomicInteger();
  private static final AtomicLong OWNER_SEQ = new AtomicLong(8_000_000_000L);
  public static final int DAYS_PER_MONTH = 28;
  public static final long DAILY_AMOUNT = 10_000L;

  private final JdbcTemplate jdbc;
  private final SettlementPerfFixture fixture;
  private final MutableClock clock;

  /** 넣은 결제를 다시 찾아 지우기 위한 표지와 가맹점 목록. */
  public record Loaded(String tag, List<Long> merchantIds, LocalDate date, Plan plan) {}

  /**
   * 새 날짜에 가맹점 {@code merchants} 곳(SQL 로 한 번에), 결제 {@code payments} 건을 만들고 시계를 다음 날 오전 9시로 옮긴다. 정산이 반영해야 하는 값은 {@code plan} 에 담는다.
   */
  public Loaded loadDay(int merchants, int payments) {
    LocalDate date = fixture.startDay();
    List<Long> merchantIds =
        jdbc.queryForList(
            "insert into merchant (cashback_eligible, created_at, status, name, address)"
                + " select false, now(), 'ACTIVE', '규모측정가맹점' || g, '서울' from generate_series(1, ?) g"
                + " returning id",
            Long.class,
            merchants);

    String tag = UUID.randomUUID().toString().substring(0, 8);
    String ids = merchantIds.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElseThrow();
    jdbc.update(
        "insert into payment (amount, cashback_used_amount, completed_at, canceled_at, merchant_id,"
            + " requested_at, wallet_id, wallet_used_amount, status, idempotency_key)"
            + " select 1000 + (g % 7) * 500, 0, ts, case when g % 5 = 0 then ts + interval '1 second' end,"
            + " (array[" + ids + "])[1 + g % " + merchants + "], ts, 1, 1000 + (g % 7) * 500,"
            + " case when g % 5 = 0 then 'CANCELED' else 'COMPLETED' end, ? || '-' || g"
            + " from (select g, ?::timestamp + (g % " + SECONDS_IN_DAY + ") * interval '1 second' as ts"
            + " from generate_series(1, ?) g) t",
        "scale-" + tag,
        date.atStartOfDay().toString(),
        payments);

    Map<Long, long[]> sums = new LinkedHashMap<>();
    for (Long id : merchantIds) {
      sums.put(id, new long[2]);
    }
    for (int g = 1; g <= payments; g++) {
      long[] s = sums.get(merchantIds.get(g % merchants));
      long amount = 1_000L + (g % 7) * 500L;
      s[0] += amount;
      if (g % 5 == 0) {
        s[1] += amount;
      }
    }
    Map<Long, Expected> expected = new LinkedHashMap<>();
    sums.forEach((id, s) -> expected.put(id, new Expected(s[0], s[1])));

    fixture.moveToNextDay(date);
    return new Loaded(tag, merchantIds, date, new Plan(date, expected));
  }

  /** 넣은 결제·가맹점과 그 날짜의 일 정산 줄을 지운다. 이후 실행과 다른 측정에 영향을 주지 않게 한다. */
  public void cleanUp(Loaded loaded) {
    jdbc.update("delete from payment where idempotency_key like ?", "scale-" + loaded.tag() + "-%");
    jdbc.update("delete from daily_settlement where settlement_date = ?", loaded.date());
    jdbc.update(
        "delete from merchant where id between ? and ?",
        loaded.merchantIds().getFirst(),
        loaded.merchantIds().getLast());
  }

  /** 월 지급 규모 측정용으로 넣은 한 달치 데이터. 가맹점마다 점주·계좌가 하나씩이고 지급 기대액은 모두 같다. */
  public record LoadedMonth(
      YearMonth month, List<Long> merchantIds, List<Long> ownerIds, long payout) {}

  /**
   * 새 달에 가맹점 {@code merchants} 곳과 점주 계좌를 만들고, 가맹점마다 {@link #DAYS_PER_MONTH} 일치 일 정산 줄을 SQL 로 한 번에 넣는다. 시계는 다음 달 1일 오전 9시로
   * 옮긴다(월 정산은 지난달만 만들 수 있다). 월 지급은 일 정산 줄을 합산하므로 결제는 만들지 않는다.
   */
  public LoadedMonth loadMonth(int merchants) {
    YearMonth month = freshMonth();
    List<Long> ownerIds = new java.util.ArrayList<>();
    for (int i = 0; i < merchants; i++) {
      ownerIds.add(OWNER_SEQ.incrementAndGet());
    }
    String owners = ownerIds.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElseThrow();
    jdbc.update(
        "insert into account (balance, created_at, user_id) select 0, now(), u from unnest(array["
            + owners
            + "]::bigint[]) u");
    List<Long> merchantIds =
        jdbc.queryForList(
            "insert into merchant (cashback_eligible, created_at, status, name, address, owner_id)"
                + " select false, now(), 'ACTIVE', '규모측정가맹점', '서울', u from unnest(array["
                + owners
                + "]::bigint[]) u returning id",
            Long.class);
    String ids = merchantIds.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElseThrow();
    jdbc.update(
        "insert into daily_settlement (settlement_date, cancel_total, carry_in, carry_out,"
            + " confirmed_amount, created_at, merchant_id, net_sales, payment_total)"
            + " select ?::date + (i - 1), 0, 0, 0, ?, now(), m, ?, ?"
            + " from generate_series(1, ?) i, unnest(array["
            + ids
            + "]::bigint[]) m",
        month.atDay(1).toString(),
        DAILY_AMOUNT,
        DAILY_AMOUNT,
        DAILY_AMOUNT,
        DAYS_PER_MONTH);
    clock.set(month.plusMonths(1).atDay(1).atTime(9, 0).atZone(clock.getZone()).toInstant());
    return new LoadedMonth(month, merchantIds, ownerIds, DAILY_AMOUNT * DAYS_PER_MONTH);
  }

  /** 월 지급 규모 측정이 만든 가맹점·계좌·정산·원장 줄을 모두 지운다. */
  public void cleanUpMonth(LoadedMonth loaded) {
    long ownerFirst = loaded.ownerIds().getFirst();
    long ownerLast = loaded.ownerIds().getLast();
    long merchantFirst = loaded.merchantIds().getFirst();
    long merchantLast = loaded.merchantIds().getLast();
    jdbc.update(
        "delete from account_transaction where account_id in"
            + " (select id from account where user_id between ? and ?)",
        ownerFirst,
        ownerLast);
    jdbc.update("delete from account where user_id between ? and ?", ownerFirst, ownerLast);
    jdbc.update(
        "delete from monthly_settlement where merchant_id between ? and ?",
        merchantFirst,
        merchantLast);
    jdbc.update(
        "delete from daily_settlement where merchant_id between ? and ?",
        merchantFirst,
        merchantLast);
    jdbc.update("delete from merchant where id between ? and ?", merchantFirst, merchantLast);
  }

  /** 월 지급 규모 측정의 결과 확인: 월 정산 줄 수, 지급 완료이고 금액이 기대와 같은 줄 수. */
  public long[] monthlyOutcome(LoadedMonth loaded) {
    long first = loaded.merchantIds().getFirst();
    long last = loaded.merchantIds().getLast();
    Long rows =
        jdbc.queryForObject(
            "select count(*) from monthly_settlement where merchant_id between ? and ?",
            Long.class,
            first,
            last);
    Long paidRows =
        jdbc.queryForObject(
            "select count(*) from monthly_settlement where merchant_id between ? and ?"
                + " and status = 'PAID' and payout_amount = ?",
            Long.class,
            first,
            last,
            loaded.payout());
    Long accountsPaid =
        jdbc.queryForObject(
            "select count(*) from account where user_id between ? and ? and balance = ?",
            Long.class,
            loaded.ownerIds().getFirst(),
            loaded.ownerIds().getLast(),
            loaded.payout());
    Long payoutLines =
        jdbc.queryForObject(
            "select count(*) from account_transaction t join account a on a.id = t.account_id"
                + " where a.user_id between ? and ? and t.type = 'SETTLEMENT_PAYOUT'",
            Long.class,
            loaded.ownerIds().getFirst(),
            loaded.ownerIds().getLast());
    return new long[] {rows, paidRows, accountsPaid, payoutLines};
  }

  /** 결제·일 정산·월 정산이 모두 없는 달. 픽스처의 달 번호와 겹치지 않게 먼 미래에서 고른다. */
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
}
