package com.back.nbe1214finalhot6.domain.settlement.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.dto.UnsettledPeriod;
import com.back.nbe1214finalhot6.domain.settlement.exception.SettlementErrorCode;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.repository.MerchantSalesRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/** 하루치 정산 대상을 모아 가맹점마다 처리한다. 가맹점 한 곳의 실패가 다른 곳에 영향을 주지 않도록 트랜잭션은 열지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DailySettlementService {

  private static final List<PaymentStatus> COMPLETED_STATUSES =
      List.of(PaymentStatus.COMPLETED, PaymentStatus.CANCELED);

  private final MerchantSalesRepository merchantSalesRepository;
  private final DailySettlementRepository settlementRepository;
  private final DailySettlementProcessor processor;
  private final SettlementBatchExecutor batchExecutor;
  private final Clock clock;

  /**
   * 가장 최근에 정산된 날짜부터 lastDate 까지 날짜 순서대로 정산한다. 서버가 꺼져 있어 건너뛴 날도 이어서 채워야 전일 이월이 끊기지 않는다.
   * 정산 이력이 없으면 lastDate 하루만 정산한다. 실패한 가맹점이 있는 날짜에서 멈추고, 다음 실행이 그 날짜부터 다시 시작한다.
   */
  public List<SettlementRunResult> settleUntil(LocalDate lastDate) {
    LocalDate from =
        settlementRepository
            .findLatestSettlementDate()
            .filter(latest -> !latest.isAfter(lastDate))
            .orElse(lastDate);

    List<SettlementRunResult> results = new ArrayList<>();
    for (LocalDate date = from; !date.isAfter(lastDate); date = date.plusDays(1)) {
      SettlementRunResult result = settle(date);
      results.add(result);
      if (result.failed() > 0) {
        break;
      }
    }
    return results;
  }

  /**
   * 그달의 결제가 일 정산에서 빠졌는지 본다. 일 정산은 가장 최근 정산일부터만 날짜를 채우므로, 첫 일 정산일보다 앞선 결제는 일 정산에 들어가지 않는다. 월 정산이 그 합계로 건을
   * 만들면 빠진 매출이 지급으로 확정되고 나중에 채워도 바뀌지 않는다. 앞 날짜를 뒤늦게 채우면 이미 계산된 뒷날의 전일 이월이 어긋나므로 자동으로 채우지 않고 알리기만 한다.
   *
   * <p>검사 구간은 그달 1일부터 첫 일 정산일 전날까지이고, 첫 일 정산일이 그달 이후이거나 일 정산 이력이 없으면 그달 전체다. 월 정산 합산과 같이 활성 가맹점의 완료·취소 결제만 본다.
   *
   * @return 빠진 구간. 빠진 결제가 없으면 빈 값
   */
  public Optional<UnsettledPeriod> findUnsettledPeriod(YearMonth month) {
    LocalDate monthStart = month.atDay(1);
    LocalDate nextMonthStart = month.plusMonths(1).atDay(1);
    LocalDate firstSettlement =
        settlementRepository.findEarliestSettlementDate().orElse(nextMonthStart);
    // 검사 구간의 끝(포함하지 않음). 첫 일 정산일과 다음 달 1일 중 이른 날이다
    LocalDate periodEnd = firstSettlement.isBefore(nextMonthStart) ? firstSettlement : nextMonthStart;
    if (!periodEnd.isAfter(monthStart)) {
      return Optional.empty();
    }
    boolean hasSales =
        merchantSalesRepository.existsActiveSalesBetween(
            monthStart.atStartOfDay(),
            periodEnd.atStartOfDay(),
            COMPLETED_STATUSES,
            PaymentStatus.CANCELED);
    return hasSales
        ? Optional.of(new UnsettledPeriod(monthStart, periodEnd.minusDays(1)))
        : Optional.empty();
  }

  public SettlementRunResult settle(LocalDate date) {
    if (!date.isBefore(LocalDate.now(clock))) {
      throw new BusinessException(SettlementErrorCode.SETTLEMENT_DATE_NOT_ALLOWED);
    }

    LocalDateTime start = date.atStartOfDay();
    LocalDateTime end = date.plusDays(1).atStartOfDay();
    Map<Long, Long> payments =
        toMap(merchantSalesRepository.sumByCompletedAt(start, end, COMPLETED_STATUSES));
    Map<Long, Long> cancels =
        toMap(merchantSalesRepository.sumByCanceledAt(start, end, PaymentStatus.CANCELED));

    Set<Long> targets = new TreeSet<>();
    targets.addAll(payments.keySet());
    targets.addAll(cancels.keySet());
    settlementRepository
        .findCarryTargets(date.minusDays(1))
        .forEach(previous -> targets.add(previous.getMerchantId()));

    AtomicInteger created = new AtomicInteger();
    AtomicInteger skipped = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    batchExecutor.forEach(
        targets,
        merchantId -> {
          try {
            boolean isNew =
                processor.settleOne(
                    merchantId,
                    date,
                    payments.getOrDefault(merchantId, 0L),
                    cancels.getOrDefault(merchantId, 0L));
            (isNew ? created : skipped).incrementAndGet();
          } catch (DataIntegrityViolationException e) {
            // 동시에 실행되어 이미 저장된 경우만 건너뛰고, 그 밖의 무결성 오류는 실패로 센다
            if (settlementRepository.existsByMerchantIdAndSettlementDate(merchantId, date)) {
              skipped.incrementAndGet();
            } else {
              failed.incrementAndGet();
              log.error("일 정산 무결성 오류 merchantId={}, date={}", merchantId, date, e);
            }
          } catch (RuntimeException e) {
            failed.incrementAndGet();
            log.error("일 정산 실패 merchantId={}, date={}", merchantId, date, e);
          }
        });
    return new SettlementRunResult(date, created.get(), skipped.get(), failed.get());
  }

  private Map<Long, Long> toMap(List<MerchantSales> sales) {
    Map<Long, Long> result = new HashMap<>();
    sales.forEach(sale -> result.put(sale.merchantId(), sale.total()));
    return result;
  }
}
