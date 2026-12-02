package com.back.nbe1214finalhot6.domain.settlement.repository;

import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementItem;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.entity.DailySettlement;
import java.time.LocalDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 운영자 조회용 일 정산 읽기 전용 저장소. 가맹점 이름을 함께 읽고, 정산 데이터는 바꾸지 않는다. */
public interface AdminDailySettlementReader extends Repository<DailySettlement, Long> {

  // 가맹점 이름순, 같으면 번호순
  @Query(
      value =
          "select new com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementItem("
              + "s.merchantId, m.name, s.paymentTotal, s.cancelTotal, s.netSales, "
              + "s.carryIn, s.confirmedAmount, s.carryOut) "
              + "from DailySettlement s, Merchant m "
              + "where s.settlementDate = :date and m.id = s.merchantId "
              + "order by m.name asc, s.merchantId asc",
      countQuery = "select count(s) from DailySettlement s where s.settlementDate = :date")
  Page<AdminDailySettlementItem> findItems(@Param("date") LocalDate date, Pageable pageable);

  @Query(
      "select new com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementSummary("
          + "count(s), coalesce(sum(s.paymentTotal), 0L), coalesce(sum(s.cancelTotal), 0L), "
          + "coalesce(sum(s.netSales), 0L), coalesce(sum(s.confirmedAmount), 0L)) "
          + "from DailySettlement s where s.settlementDate = :date")
  AdminDailySettlementSummary summarize(@Param("date") LocalDate date);
}
