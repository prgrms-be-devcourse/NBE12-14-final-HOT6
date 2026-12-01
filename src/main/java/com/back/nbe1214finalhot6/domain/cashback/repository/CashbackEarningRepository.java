package com.back.nbe1214finalhot6.domain.cashback.repository;

import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 적립 건. 상태를 바꾸는 쿼리는 영속성 컨텍스트를 비우지 않는다. 결제 트랜잭션이 먼저 읽어 둔 엔티티(결제 등)가 분리되면 이후 변경이 저장되지 않기
 * 때문이다.
 */
public interface CashbackEarningRepository
    extends JpaRepository<CashbackEarning, Long>, JpaSpecificationExecutor<CashbackEarning> {

  /** 결제로 적립 건을 찾는다. {@code reserve} 가 같은 결제를 다시 받았는지 판단하는 멱등 키다. */
  Optional<CashbackEarning> findByPaymentId(Long paymentId);

  /**
   * 적립 예정({@code PENDING}) 건만 취소로 바꾼다. 바꾸면 1, 이미 다른 상태면 0 을 돌려준다. 상태를 확인하고 바꾸는 것이 한 문장이라, 지급 배치와
   * 동시에 와도 한쪽만 성공한다.
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update CashbackEarning e set e.status = :canceled, e.canceledAt = :now
      where e.id = :id and e.status = :pending
      """)
  int cancelIfPending(
      @Param("id") Long id,
      @Param("now") LocalDateTime now,
      @Param("pending") EarningStatus pending,
      @Param("canceled") EarningStatus canceled);

  /** 현재 상태. 엔티티가 아니라 값만 읽어서 컨텍스트에 남은 낡은 엔티티의 영향을 받지 않는다. */
  @Query("select e.status from CashbackEarning e where e.id = :id")
  Optional<EarningStatus> findStatus(@Param("id") Long id);
  /**
   * 지급 대상 적립 건의 ID. 적립 예정이고 지급 예정 시각이 지난 건을 ID 순으로 {@code afterId} 이후부터 돌려준다. 지급에 실패한 건이 같은 배치에서
   * 계속 다시 잡히지 않도록 마지막으로 처리한 ID 를 넘겨 이어서 읽는다.
   */
  @Query(
      """
      select e.id from CashbackEarning e
      where e.status = :pending and e.payableAt <= :now and e.id > :afterId
      order by e.id
      """)
  List<Long> findPayableIds(
      @Param("now") LocalDateTime now,
      @Param("afterId") Long afterId,
      @Param("pending") EarningStatus pending,
      Pageable pageable);

  /**
   * 적립 예정({@code PENDING}) 건만 지급 완료로 바꾼다. 바꾸면 1, 이미 취소·지급됐으면 0 을 돌려준다. 상태를 확인하고 바꾸는 것이 한 문장이라
   * 취소와 동시에 와도 한쪽만 성공한다.
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update CashbackEarning e set e.status = :paid, e.paidAt = :now
      where e.id = :id and e.status = :pending and e.payableAt <= :now
      """)
  int markPaidIfPending(
      @Param("id") Long id,
      @Param("now") LocalDateTime now,
      @Param("pending") EarningStatus pending,
      @Param("paid") EarningStatus paid);

  /** 해당 상태 적립 건의 건수와 금액 합계. 없으면 0 이다. */
  @Query(
      """
      select count(e) as count, coalesce(sum(e.amount), 0L) as amount
      from CashbackEarning e where e.status = :status
      """)
  PayableTotal totalByStatus(@Param("status") EarningStatus status);

  /** 지급 예정 시각이 지난 적립 예정 건의 건수와 금액 합계. {@link #findPayableIds} 와 같은 조건이다. */
  @Query(
      """
      select count(e) as count, coalesce(sum(e.amount), 0L) as amount
      from CashbackEarning e where e.status = :pending and e.payableAt <= :now
      """)
  PayableTotal totalPayable(
      @Param("now") LocalDateTime now, @Param("pending") EarningStatus pending);

  /** 아직 시각이 되지 않은 적립 예정 건 중 가장 이른 지급 예정 시각. 없으면 null 이다. */
  @Query(
      """
      select min(e.payableAt) from CashbackEarning e
      where e.status = :pending and e.payableAt > :now
      """)
  LocalDateTime findNextPayableAt(
      @Param("now") LocalDateTime now, @Param("pending") EarningStatus pending);

  /** 지급 완료({@code PAID}) 건만 회수로 바꾼다. 바꾸면 1, 이미 다른 상태면 0 을 돌려준다. */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update CashbackEarning e set e.status = :clawedBack, e.canceledAt = :now
      where e.id = :id and e.status = :paid
      """)
  int clawBackIfPaid(
      @Param("id") Long id,
      @Param("now") LocalDateTime now,
      @Param("paid") EarningStatus paid,
      @Param("clawedBack") EarningStatus clawedBack);

  /** 한 이용자(지갑)의 적립 내역. 정렬과 페이지는 호출한 쪽이 정한다. */
  Page<CashbackEarning> findByWalletId(Long walletId, Pageable pageable);

  /** 한 이용자의 적립 내역 중 해당 상태만. */
  Page<CashbackEarning> findByWalletIdAndStatus(
      Long walletId, EarningStatus status, Pageable pageable);

  /** 월마다 가장 늦은 지급·취소 시각. 시계열이 월 말 이후 어느 날짜까지 이어지는지 판단할 때 쓴다. */
  @Query(
      """
      select e.limitMonth as limitMonth, max(e.paidAt) as lastPaidAt, max(e.canceledAt) as lastCanceledAt
      from CashbackEarning e where e.limitMonth is not null
      group by e.limitMonth
      """)
  List<EarningExtent> findExtents();

  /** 한 달에 속한 적립(제외 건 제외)의 접수일별 금액 합. 확보 금액의 증가분이다. */
  @Query(
      """
      select cast(e.requestedAt as LocalDate) as day, sum(e.amount) as amount
      from CashbackEarning e where e.limitMonth = :month
      group by cast(e.requestedAt as LocalDate)
      """)
  List<DailyAmount> sumReservedByDay(@Param("month") java.time.LocalDate month);

  /** 한 달에 속한 적립의 지급일별 금액 합. 회수된 건도 지급일에 포함한다(회수해도 예산은 되돌리지 않는다). */
  @Query(
      """
      select cast(e.paidAt as LocalDate) as day, sum(e.amount) as amount
      from CashbackEarning e where e.limitMonth = :month and e.paidAt is not null
      group by cast(e.paidAt as LocalDate)
      """)
  List<DailyAmount> sumPaidByDay(@Param("month") java.time.LocalDate month);

  /** 한 달에 속한 지급 전 취소 건의 취소일별 금액 합. 확보 금액이 돌아온 만큼이다. */
  @Query(
      """
      select cast(e.canceledAt as LocalDate) as day, sum(e.amount) as amount
      from CashbackEarning e
      where e.limitMonth = :month and e.status = :canceled and e.canceledAt is not null
      group by cast(e.canceledAt as LocalDate)
      """)
  List<DailyAmount> sumCanceledByDay(
      @Param("month") java.time.LocalDate month, @Param("canceled") EarningStatus canceled);

  /**
   * 한 이용자의 적립 건을 상태별로 묶어 건수와 금액 합계를 돌려준다. 접수 시각이 {@code from} 이상 {@code to} 미만인 건만 센다. 읽기만 한다.
   */
  @Query(
      """
      select e.status as status, count(e) as count, coalesce(sum(e.amount), 0L) as amount
      from CashbackEarning e
      where e.walletId = :walletId and e.requestedAt >= :from and e.requestedAt < :to
      group by e.status
      """)
  List<EarningStatusTotal> summarizeByStatus(
      @Param("walletId") Long walletId,
      @Param("from") LocalDateTime from,
      @Param("to") LocalDateTime to);

  /** 접수 시각이 {@code from} 이상 {@code to} 미만이고 상태가 {@code statuses} 중 하나인 적립액을 적용 요율별로 더한다. 없으면 빈 목록이다. 읽기만 한다. */
  @Query(
      """
      select e.appliedRate as rate, sum(e.amount) as amount from CashbackEarning e
      where e.requestedAt >= :from and e.requestedAt < :to and e.status in :statuses
      group by e.appliedRate
      """)
  List<RateAmount> sumAmountByAppliedRate(
      @Param("from") LocalDateTime from,
      @Param("to") LocalDateTime to,
      @Param("statuses") Collection<EarningStatus> statuses);

  /** 접수 기간의 데브머니 결제금액 합계. 상태가 {@code statuses} 중 하나인 건만 더하며 없으면 0 이다. */
  @Query(
      """
      select coalesce(sum(e.walletUsedAmount), 0L) from CashbackEarning e
      where e.requestedAt >= :from and e.requestedAt < :to and e.status in :statuses
      """)
  long sumWalletUsedRequestedBetween(
      @Param("from") LocalDateTime from,
      @Param("to") LocalDateTime to,
      @Param("statuses") Collection<EarningStatus> statuses);

  boolean existsByRequestedAtBefore(LocalDateTime time);

  /** {@link #sumAmountByAppliedRate} 와 같은 조건의 적립액을 접수일별로 더한다. 적립 건이 없는 날은 결과에 없다. */
  @Query(
      """
      select cast(e.requestedAt as LocalDate) as day, sum(e.amount) as amount
      from CashbackEarning e
      where e.requestedAt >= :from and e.requestedAt < :to and e.status in :statuses
      group by cast(e.requestedAt as LocalDate)
      """)
  List<DailyAmount> sumAmountByRequestedDay(
      @Param("from") LocalDateTime from,
      @Param("to") LocalDateTime to,
      @Param("statuses") Collection<EarningStatus> statuses);
}
