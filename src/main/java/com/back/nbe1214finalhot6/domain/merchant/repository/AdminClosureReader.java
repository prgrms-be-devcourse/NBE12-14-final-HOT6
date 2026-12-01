package com.back.nbe1214finalhot6.domain.merchant.repository;

import com.back.nbe1214finalhot6.domain.merchant.dto.AdminClosureRow;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosure;
import com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 운영자 조회용 해지 정산 읽기 전용 저장소. 해지 데이터를 바꾸지 않는다. */
public interface AdminClosureReader extends Repository<MerchantClosure, Long> {

  // 최근에 신청한 순
  @Query(
      value =
          "select new com.back.nbe1214finalhot6.domain.merchant.dto.AdminClosureRow("
              + "c.merchantId, m.name, m.status, c.requestedAt, c.closedAt) "
              + "from MerchantClosure c, Merchant m "
              + "where m.id = c.merchantId "
              + "order by c.requestedAt desc, c.id desc",
      countQuery = "select count(c) from MerchantClosure c")
  Page<AdminClosureRow> findRows(Pageable pageable);

  // 가맹점별 해지 차감액의 합
  @Query(
      "select new com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales("
          + "d.merchantId, sum(d.amount)) "
          + "from MerchantClosureDeduction d where d.merchantId in :merchantIds "
          + "group by d.merchantId")
  List<MerchantSales> sumDeductions(@Param("merchantIds") Collection<Long> merchantIds);

  // 가맹점별 월 정산 지급액의 합. 지급 완료와 지급 대기를 따로 구한다
  @Query(
      "select new com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales("
          + "s.merchantId, sum(s.payoutAmount)) "
          + "from MonthlySettlement s "
          + "where s.merchantId in :merchantIds and s.status = :status "
          + "group by s.merchantId")
  List<MerchantSales> sumPayoutsByStatus(
      @Param("merchantIds") Collection<Long> merchantIds,
      @Param("status") MonthlySettlementStatus status);
}
