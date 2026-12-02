package com.back.nbe1214finalhot6.domain.settlement.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.service.AdminSettlementQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "정산", description = "정산 운영자 API")
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class SettlementAdminQueryController {

  private final AdminSettlementQueryService queryService;
  private final Clock clock;

  @Operation(
      summary = "일 정산 결과 조회",
      description =
          "날짜의 일 정산을 가맹점 이름순으로 조회하고, 그날 전체의 결제·취소·순매출·확정액 합계를 함께 돌려준다. "
              + "날짜를 생략하면 어제를 조회한다. 오늘 이후는 조회할 수 없다(STL-001). "
              + "size 는 최대 50이다")
  @GetMapping("/daily")
  public ApiResponse<AdminDailySettlementListResponse> getDaily(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    LocalDate target = date != null ? date : LocalDate.now(clock).minusDays(1);
    return ApiResponse.ok(queryService.getDaily(target, page, size));
  }

  @Operation(
      summary = "월 정산 결과 조회",
      description =
          "달의 월 정산을 가맹점 이름순으로 조회하고, 지급 완료와 대기의 건수·금액 합계를 함께 돌려준다. "
              + "달을 생략하면 지난달을 조회한다. 이번 달 이후는 조회할 수 없다(STL-003). "
              + "size 는 최대 50이다")
  @GetMapping("/monthly")
  public ApiResponse<AdminMonthlySettlementListResponse> getMonthly(
      @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    YearMonth target = month != null ? month : YearMonth.now(clock).minusMonths(1);
    return ApiResponse.ok(queryService.getMonthly(target, page, size));
  }
}
