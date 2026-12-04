package com.back.nbe1214finalhot6.domain.settlement.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.PageResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.exception.SettlementErrorCode;
import com.back.nbe1214finalhot6.domain.settlement.repository.AdminDailySettlementReader;
import com.back.nbe1214finalhot6.domain.settlement.repository.AdminMonthlySettlementReader;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 운영자가 날짜(월)를 골라 가맹점별 정산 결과를 보는 조회 서비스. 읽기만 하고 정산을 바꾸지 않는다. */
@Service
@RequiredArgsConstructor
public class AdminSettlementQueryService {

  static final int MAX_PAGE_SIZE = 50;

  private final AdminDailySettlementReader dailyReader;
  private final AdminMonthlySettlementReader monthlyReader;
  private final Clock clock;

  /**
   * 그날의 일 정산을 가맹점 이름순으로 조회하고 전체 합계를 함께 돌려준다.
   *
   * @param size 한 페이지 건수. {@value #MAX_PAGE_SIZE} 을 넘으면 그 값으로 줄인다
   * @throws BusinessException 오늘 이후 날짜이면 STL-001
   */
  @Transactional(readOnly = true)
  public AdminDailySettlementListResponse getDaily(LocalDate date, int page, int size) {
    if (!date.isBefore(LocalDate.now(clock))) {
      throw new BusinessException(SettlementErrorCode.SETTLEMENT_DATE_NOT_ALLOWED);
    }
    return new AdminDailySettlementListResponse(
        date,
        dailyReader.summarize(date),
        PageResponse.from(dailyReader.findItems(date, pageable(page, size))));
  }

  /**
   * 그 달의 월 정산을 가맹점 이름순으로 조회하고 지급 완료와 대기 합계를 함께 돌려준다.
   *
   * @param size 한 페이지 건수. {@value #MAX_PAGE_SIZE} 을 넘으면 그 값으로 줄인다
   * @throws BusinessException 이번 달 이후이면 STL-003
   */
  @Transactional(readOnly = true)
  public AdminMonthlySettlementListResponse getMonthly(YearMonth month, int page, int size) {
    if (!month.isBefore(YearMonth.now(clock))) {
      throw new BusinessException(SettlementErrorCode.SETTLEMENT_MONTH_NOT_ALLOWED);
    }
    LocalDate firstDay = month.atDay(1);
    return new AdminMonthlySettlementListResponse(
        month,
        monthlyReader.summarize(firstDay),
        PageResponse.from(monthlyReader.findItems(firstDay, pageable(page, size))));
  }

  // 정렬은 쿼리가 정한다
  private Pageable pageable(int page, int size) {
    return PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
  }
}
