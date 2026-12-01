package com.back.nbe1214finalhot6.domain.merchant.service;

import com.back.nbe1214finalhot6.common.response.PageResponse;
import com.back.nbe1214finalhot6.domain.merchant.dto.AdminClosureItem;
import com.back.nbe1214finalhot6.domain.merchant.dto.AdminClosureRow;
import com.back.nbe1214finalhot6.domain.merchant.repository.AdminClosureReader;
import com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 운영자가 해지를 신청한 가맹점의 정산 결과를 보는 조회 서비스. 읽기만 한다. */
@Service
@RequiredArgsConstructor
public class AdminClosureQueryService {

  static final int MAX_PAGE_SIZE = 50;

  private final AdminClosureReader reader;

  /**
   * 해지를 신청한 가맹점을 최근 신청 순으로 조회하고, 가맹점마다 해지 차감액과 월 정산 지급 완료·지급 대기 금액의 합을 붙인다. 합계는 이번 페이지의 가맹점만 묶어서 구한다.
   *
   * @param size 한 페이지 건수. {@value #MAX_PAGE_SIZE} 을 넘으면 그 값으로 줄인다
   */
  @Transactional(readOnly = true)
  public PageResponse<AdminClosureItem> getClosures(int page, int size) {
    Page<AdminClosureRow> rows =
        reader.findRows(
            PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE)));
    List<Long> merchantIds = rows.getContent().stream().map(AdminClosureRow::merchantId).toList();
    if (merchantIds.isEmpty()) {
      return PageResponse.from(rows.map(row -> AdminClosureItem.of(row, 0, 0, 0)));
    }
    Map<Long, Long> deductions = toMap(reader.sumDeductions(merchantIds));
    Map<Long, Long> paid =
        toMap(reader.sumPayoutsByStatus(merchantIds, MonthlySettlementStatus.PAID));
    Map<Long, Long> pending =
        toMap(reader.sumPayoutsByStatus(merchantIds, MonthlySettlementStatus.PENDING));
    return PageResponse.from(
        rows.map(
            row ->
                AdminClosureItem.of(
                    row,
                    deductions.getOrDefault(row.merchantId(), 0L),
                    paid.getOrDefault(row.merchantId(), 0L),
                    pending.getOrDefault(row.merchantId(), 0L))));
  }

  private Map<Long, Long> toMap(List<MerchantSales> sales) {
    return sales.stream()
        .collect(Collectors.toMap(MerchantSales::merchantId, MerchantSales::total, Long::sum));
  }
}
