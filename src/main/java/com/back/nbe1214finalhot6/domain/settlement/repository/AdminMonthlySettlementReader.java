package com.back.nbe1214finalhot6.domain.settlement.repository;

import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementItem;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import java.time.LocalDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 운영자 조회용 월 정산 읽기 전용 저장소. 가맹점 이름을 함께 읽고, 정산 데이터는 바꾸지 않는다. */
public interface AdminMonthlySettlementReader extends Repository<MonthlySettlement, Long> {

  // 가맹점 이름순, 같으면 번호순. month 는 그 달 1일이다
  @Query(
      value =
          "select new com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementItem("
              + "s.merchantId, m.name, s.payoutAmount, s.status, s.paidAt) "
              + "from MonthlySettlement s, Merchant m "
              + "where s.settlementMonth = :month and m.id = s.merchantId "
              + "order by m.name asc, s.merchantId asc",
      countQuery = "select count(s) from MonthlySettlement s where s.settlementMonth = :month")
  Page<AdminMonthlySettlementItem> findItems(@Param("month") LocalDate month, Pageable pageable);

  @Query(
      "select new com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementSummary("
          + "count(case when s.status = com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus.PAID then 1 end), "
          + "count(case when s.status = com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus.PENDING then 1 end), "
          + "coalesce(sum(case when s.status = com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus.PAID then s.payoutAmount else 0L end), 0L), "
          + "coalesce(sum(case when s.status = com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus.PENDING then s.payoutAmount else 0L end), 0L)) "
          + "from MonthlySettlement s where s.settlementMonth = :month")
  AdminMonthlySettlementSummary summarize(@Param("month") LocalDate month);
}
