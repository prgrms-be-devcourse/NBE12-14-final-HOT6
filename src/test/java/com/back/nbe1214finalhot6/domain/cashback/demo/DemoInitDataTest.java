package com.back.nbe1214finalhot6.domain.cashback.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyLimitUsageResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackForecastAccuracyService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackMonthRatioService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackRateSuggestionService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackSameMonthReferenceService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackStatisticsService;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.reconciliation.service.CashbackBalanceCheck;
import com.back.nbe1214finalhot6.domain.reconciliation.service.CashbackBudgetCheck;
import com.back.nbe1214finalhot6.domain.reconciliation.service.CashbackEarningCheck;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletOpeningService;
import com.back.nbe1214finalhot6.setting.repository.OperatorSettingScheduleRepository;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingAdminService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class DemoInitDataTest {

  private static final String PASSWORD = "Demo1234!";
  private static final String PIN = "135790";

  @Autowired private UserRepository userRepository;
  @Autowired private MerchantRepository merchantRepository;
  @Autowired private WalletOpeningService walletOpeningService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private OperatorSettingAdminService settingAdminService;
  @Autowired private DemoCashbackSeeder seeder;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private OperatorSettingScheduleRepository scheduleRepository;
  @Autowired private Clock clock;

  @Autowired private CashbackBudgetCheck budgetCheck;
  @Autowired private CashbackEarningCheck earningCheck;
  @Autowired private CashbackBalanceCheck balanceCheck;
  @Autowired private CashbackRateSuggestionService rateSuggestionService;
  @Autowired private CashbackSameMonthReferenceService sameMonthService;
  @Autowired private CashbackMonthRatioService monthRatioService;
  @Autowired private CashbackStatisticsService statisticsService;
  @Autowired private CashbackForecastAccuracyService accuracyService;

  private DemoInitData demo(boolean enabled, String password, String pin) {
    return new DemoInitData(
        new DemoDataProperties(enabled, password, pin),
        userRepository,
        merchantRepository,
        walletOpeningService,
        passwordEncoder,
        settingAdminService,
        seeder,
        jdbc,
        clock);
  }

  private void setToday(String date) {
    ((MutableClock) clock)
        .set(LocalDate.parse(date).atTime(12, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant());
  }

  private long count(String table) {
    return jdbc.queryForObject("select count(*) from " + table, Long.class);
  }

  // 목적: 실행한 날짜가 달라도 원장 대사가 맞고 지표를 계산할 자료가 채워지는지 확인한다(연초, 달 중간, 연말).
  @ParameterizedTest
  @CsvSource({"2027-01-01", "2026-06-15", "2026-12-31"})
  @DisplayName("빈 DB 에 만들면 대사가 맞고 지표 자료가 채워진다")
  void seedsConsistentData(String date) {
    setToday(date);
    LocalDate today = LocalDate.parse(date);

    demo(true, PASSWORD, PIN).run(null);

    assertThat(budgetCheck.check(today).mismatches()).isEmpty();
    assertThat(balanceCheck.check(today).mismatches()).isEmpty();
    assertThat(earningCheck.check(today.minusDays(1)).mismatches()).isEmpty();
    assertThat(earningCheck.check(today.minusDays(1)).checkedCount()).isPositive();

    MonthlyLimitUsageResponse usage = statisticsService.monthlyLimitUsage();
    assertThat(usage)
        .extracting("below25", "below50", "below75", "below100", "reached")
        .allSatisfy(value -> assertThat((Long) value).isPositive());
    // 인천e음 자료가 있는 달은 서비스 기록 대신 인천e음 값이 나온다
    assertThat(sameMonthService.reference().history()).hasSize(3);
    assertThat(monthRatioService.ratios(today.getYear()).ratios()).hasSize(12);
    assertThat(accuracyService.accuracy().days()).hasSize(30);
    assertThat(scheduleRepository.count()).isEqualTo(1);
    assertThat(count("cashback_policy")).isEqualTo(3);
  }

  // 목적: 달 중간에는 요율 인하 제안이 보이는 상태로 만들어지는지 확인한다.
  @ParameterizedTest
  @CsvSource({"2027-01-01", "2026-06-15", "2026-12-01"})
  @DisplayName("월말이 아니면 요율 인하 제안이 나온다")
  void suggestsRateReduction(String date) {
    setToday(date);

    demo(true, PASSWORD, PIN).run(null);

    assertThat(rateSuggestionService.suggest().status())
        .isEqualTo(RateSuggestionResponse.Status.AVAILABLE);
  }

  // 목적: 꺼 두었거나(기본값) 계정 값이 없으면 아무것도 만들지 않는지 확인한다.
  @Test
  @DisplayName("꺼져 있거나 비밀번호·PIN 이 없으면 만들지 않는다")
  void doesNothingWithoutSettings() {
    demo(false, PASSWORD, PIN).run(null);
    demo(true, "", PIN).run(null);
    demo(true, PASSWORD, "").run(null);

    assertThat(count("users")).isZero();
    assertThat(count("cashback_earning")).isZero();
    assertThat(count("cashback_monthly_budget")).isZero();
  }

  // 목적: 가입 규칙에 맞지 않는 값은 계정을 만들기 전에 거절하는지 확인한다.
  @Test
  @DisplayName("비밀번호나 PIN 이 규칙에 어긋나면 시작에 실패한다")
  void rejectsInvalidCredentials() {
    assertThatThrownBy(() -> demo(true, "short", PIN).run(null))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> demo(true, PASSWORD, "12").run(null))
        .isInstanceOf(IllegalStateException.class);
    assertThat(count("users")).isZero();
  }

  // 목적: 이미 데이터가 있으면(다시 시작한 경우 포함) 기존 값을 바꾸지 않는지 확인한다.
  @Test
  @DisplayName("데이터가 있는 DB 에서는 다시 만들지 않는다")
  void skipsWhenNotEmpty() {
    demo(true, PASSWORD, PIN).run(null);
    long users = count("users");
    long earnings = count("cashback_earning");

    demo(true, PASSWORD, PIN).run(null);

    assertThat(count("users")).isEqualTo(users);
    assertThat(count("cashback_earning")).isEqualTo(earnings);
  }

  // 목적: 자정에 만들면 오늘 적립 시각이 지금보다 늦지 않게 지금으로 맞춰지는지(미래 시각의 적립이 없는지) 확인한다.
  @org.junit.jupiter.api.Test
  @DisplayName("자정에 만들어도 미래 시각의 적립은 없다")
  void seedsAtMidnight_noFutureEarnings() {
    ((MutableClock) clock)
        .set(LocalDate.parse("2026-06-15").atStartOfDay().atZone(ZoneId.of("Asia/Seoul")).toInstant());

    demo(true, PASSWORD, PIN).run(null);

    assertThat(
            jdbc.queryForObject(
                "select count(*) from cashback_earning where requested_at > ?",
                Long.class,
                LocalDate.parse("2026-06-15").atStartOfDay()))
        .isZero();
  }
}
