package com.back.nbe1214finalhot6.domain.settlement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementItem;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminDailySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementListResponse;
import com.back.nbe1214finalhot6.domain.settlement.dto.AdminMonthlySettlementSummary;
import com.back.nbe1214finalhot6.domain.settlement.entity.DailySettlement;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlementStatus;
import com.back.nbe1214finalhot6.domain.settlement.exception.SettlementErrorCode;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.repository.MonthlySettlementRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

// docker compose 의 PostgreSQL 이 켜져 있어야 한다. 테스트 전용 DB(devpay_test)를 사용한다.
// 다른 테스트의 데이터와 섞이지 않도록 테스트마다 과거의 서로 다른 날짜(2020년)를 쓴다.
// 합계는 만들기 전과 후의 차이로 비교하고, 목록은 이 테스트가 만든 가맹점만 골라서 확인한다.
@IntegrationTest
@Transactional
class AdminSettlementQueryServiceTest {

  private static final LocalDate LIST_DAY = LocalDate.of(2020, 3, 4);
  private static final LocalDate NEGATIVE_DAY = LocalDate.of(2020, 3, 5);
  private static final LocalDate PAGING_DAY = LocalDate.of(2020, 3, 6);
  private static final LocalDate LIMIT_DAY = LocalDate.of(2020, 3, 7);
  private static final LocalDate EMPTY_DAY = LocalDate.of(2020, 3, 8);
  private static final YearMonth LIST_MONTH = YearMonth.of(2020, 3);
  private static final YearMonth EMPTY_MONTH = YearMonth.of(2020, 4);

  private long nextOwnerId = 9_600L;

  @Autowired private AdminSettlementQueryService queryService;
  @Autowired private MerchantRepository merchantRepository;
  @Autowired private DailySettlementRepository dailySettlementRepository;
  @Autowired private MonthlySettlementRepository monthlySettlementRepository;
  @Autowired private MutableClock clock;

  @Test
  @DisplayName("일 정산은 가맹점 이름순으로 보여 주고 전체 합계를 함께 돌려준다")
  void 일정산_이름순_목록과_합계() {
    AdminDailySettlementSummary before = queryService.getDaily(LIST_DAY, 0, 1).summary();
    Long second = saveMerchant("나 가맹점");
    Long first = saveMerchant("가 가맹점");
    DailySettlement secondRow = saveDaily(second, LIST_DAY, 10_000, 0, 0);
    DailySettlement firstRow = saveDaily(first, LIST_DAY, 30_000, 5_000, 0);

    AdminDailySettlementListResponse result = queryService.getDaily(LIST_DAY, 0, 50);

    assertThat(result.date()).isEqualTo(LIST_DAY);
    List<AdminDailySettlementItem> mine = itemsOf(result, first, second);
    assertThat(mine).extracting(item -> item.merchantName()).containsExactly("가 가맹점", "나 가맹점");
    assertThat(mine.getFirst().merchantId()).isEqualTo(first);
    assertThat(mine.getFirst().netSales()).isEqualTo(25_000L);
    AdminDailySettlementSummary after = result.summary();
    assertThat(after.merchantCount() - before.merchantCount()).isEqualTo(2L);
    assertThat(after.paymentTotal() - before.paymentTotal()).isEqualTo(40_000L);
    assertThat(after.cancelTotal() - before.cancelTotal()).isEqualTo(5_000L);
    assertThat(after.netSales() - before.netSales()).isEqualTo(35_000L);
    assertThat(after.confirmedAmount() - before.confirmedAmount())
        .isEqualTo(firstRow.getConfirmedAmount() + secondRow.getConfirmedAmount());
  }

  @Test
  @DisplayName("취소로 순매출이 마이너스인 가맹점도 목록과 합계에 그대로 담긴다")
  void 일정산_마이너스_순매출() {
    AdminDailySettlementSummary before = queryService.getDaily(NEGATIVE_DAY, 0, 1).summary();
    Long merchantId = saveMerchant("가 가맹점");
    DailySettlement row = saveDaily(merchantId, NEGATIVE_DAY, 0, 20_000, 0);

    AdminDailySettlementListResponse result = queryService.getDaily(NEGATIVE_DAY, 0, 50);

    AdminDailySettlementItem item = itemsOf(result, merchantId).getFirst();
    assertThat(item.netSales()).isEqualTo(-20_000L);
    assertThat(item.confirmedAmount()).isEqualTo(row.getConfirmedAmount());
    assertThat(item.carryOut()).isEqualTo(row.getCarryOut());
    assertThat(result.summary().netSales() - before.netSales()).isEqualTo(-20_000L);
  }

  @Test
  @DisplayName("정산이 없는 날은 합계가 0이고 목록이 비어 있다")
  void 일정산_없는_날() {
    AdminDailySettlementListResponse result = queryService.getDaily(EMPTY_DAY, 0, 20);

    assertThat(result.items().content()).isEmpty();
    assertThat(result.items().totalElements()).isZero();
    assertThat(result.summary().merchantCount()).isZero();
    assertThat(result.summary().paymentTotal()).isZero();
    assertThat(result.summary().confirmedAmount()).isZero();
  }

  @Test
  @DisplayName("일 정산 목록은 페이지로 나눠서 보여 주고 합계는 전체 기준이다")
  void 일정산_페이지_나누기() {
    saveDaily(saveMerchant("나 가맹점"), PAGING_DAY, 10_000, 0, 0);
    saveDaily(saveMerchant("가 가맹점"), PAGING_DAY, 30_000, 0, 0);

    AdminDailySettlementListResponse firstPage = queryService.getDaily(PAGING_DAY, 0, 1);
    AdminDailySettlementListResponse secondPage = queryService.getDaily(PAGING_DAY, 1, 1);

    assertThat(firstPage.items().content())
        .extracting(i -> i.merchantName())
        .containsExactly("가 가맹점");
    assertThat(secondPage.items().content())
        .extracting(i -> i.merchantName())
        .containsExactly("나 가맹점");
    assertThat(firstPage.items().totalElements()).isEqualTo(2);
    assertThat(firstPage.items().totalPages()).isEqualTo(2);
    assertThat(firstPage.summary().paymentTotal()).isEqualTo(40_000L);
    assertThat(secondPage.summary().paymentTotal()).isEqualTo(40_000L);
  }

  @Test
  @DisplayName("한 페이지에는 최대 50건까지만 담고, 음수 페이지는 첫 페이지로 본다")
  void 일정산_크기_상한과_음수_페이지() {
    for (int i = 0; i < 51; i++) {
      saveDaily(saveMerchant("가맹점 " + i), LIMIT_DAY, 1_000, 0, 0);
    }

    AdminDailySettlementListResponse result = queryService.getDaily(LIMIT_DAY, -3, 1_000);

    assertThat(result.items().content()).hasSize(50);
    assertThat(result.items().size()).isEqualTo(50);
    assertThat(result.items().page()).isZero();
    assertThat(result.items().totalElements()).isEqualTo(51);
    assertThat(result.items().totalPages()).isEqualTo(2);
    assertThat(result.summary().merchantCount()).isEqualTo(51L);
  }

  @Test
  @DisplayName("오늘 이후 날짜의 일 정산은 STL-001 로 거절한다")
  void 일정산_오늘이후_거절() {
    assertThatThrownBy(() -> queryService.getDaily(LocalDate.now(clock), 0, 20))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e ->
                assertThat(e.getErrorCode())
                    .isEqualTo(SettlementErrorCode.SETTLEMENT_DATE_NOT_ALLOWED));
    assertThatThrownBy(() -> queryService.getDaily(LocalDate.now(clock).plusDays(1), 0, 20))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  @DisplayName("월 정산은 가맹점 이름순으로 보여 주고 지급 완료와 대기를 나눠 합산한다")
  void 월정산_이름순_목록과_지급대기_합계() {
    AdminMonthlySettlementSummary before = queryService.getMonthly(LIST_MONTH, 0, 1).summary();
    Long second = saveMerchant("나 가맹점");
    Long first = saveMerchant("가 가맹점");
    saveMonthly(second, LIST_MONTH, 80_000, false);
    saveMonthly(first, LIST_MONTH, 120_000, true);

    AdminMonthlySettlementListResponse result = queryService.getMonthly(LIST_MONTH, 0, 50);

    assertThat(result.month()).isEqualTo(LIST_MONTH);
    var mine =
        result.items().content().stream()
            .filter(item -> item.merchantId().equals(first) || item.merchantId().equals(second))
            .toList();
    assertThat(mine).extracting(item -> item.merchantName()).containsExactly("가 가맹점", "나 가맹점");
    assertThat(mine.getFirst().status()).isEqualTo(MonthlySettlementStatus.PAID);
    assertThat(mine.getFirst().paidAt()).isNotNull();
    assertThat(mine.get(1).status()).isEqualTo(MonthlySettlementStatus.PENDING);
    assertThat(mine.get(1).paidAt()).isNull();
    AdminMonthlySettlementSummary after = result.summary();
    assertThat(after.paidCount() - before.paidCount()).isEqualTo(1L);
    assertThat(after.pendingCount() - before.pendingCount()).isEqualTo(1L);
    assertThat(after.paidAmount() - before.paidAmount()).isEqualTo(120_000L);
    assertThat(after.pendingAmount() - before.pendingAmount()).isEqualTo(80_000L);
  }

  @Test
  @DisplayName("월 정산이 없는 달은 합계가 0이고 목록이 비어 있다")
  void 월정산_없는_달() {
    AdminMonthlySettlementListResponse result = queryService.getMonthly(EMPTY_MONTH, 0, 20);

    assertThat(result.items().content()).isEmpty();
    assertThat(result.summary().paidCount()).isZero();
    assertThat(result.summary().pendingCount()).isZero();
    assertThat(result.summary().paidAmount()).isZero();
    assertThat(result.summary().pendingAmount()).isZero();
  }

  @Test
  @DisplayName("이번 달 이후의 월 정산은 STL-003 으로 거절한다")
  void 월정산_이번달이후_거절() {
    assertThatThrownBy(() -> queryService.getMonthly(YearMonth.now(clock), 0, 20))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e ->
                assertThat(e.getErrorCode())
                    .isEqualTo(SettlementErrorCode.SETTLEMENT_MONTH_NOT_ALLOWED));
  }

  // 이 테스트가 만든 가맹점의 일 정산만, 응답에 담긴 순서대로 돌려준다
  private static List<AdminDailySettlementItem> itemsOf(
      AdminDailySettlementListResponse result, Long... merchantIds) {
    List<Long> ids = List.of(merchantIds);
    return result.items().content().stream()
        .filter(item -> ids.contains(item.merchantId()))
        .toList();
  }

  private Long saveMerchant(String name) {
    return merchantRepository
        .save(Merchant.create(nextOwnerId++, name, "인천광역시 남동구 1", true))
        .getId();
  }

  private DailySettlement saveDaily(
      Long merchantId, LocalDate date, long paymentTotal, long cancelTotal, long carryIn) {
    return dailySettlementRepository.save(
        DailySettlement.create(
            merchantId, date, paymentTotal, cancelTotal, carryIn, LocalDateTime.now(clock)));
  }

  private void saveMonthly(Long merchantId, YearMonth month, long payout, boolean paid) {
    LocalDateTime now = LocalDateTime.now(clock);
    MonthlySettlement settlement =
        monthlySettlementRepository.save(
            MonthlySettlement.create(merchantId, month.atDay(1), payout, now));
    if (paid) {
      settlement.markPaid(now);
    }
  }
}
