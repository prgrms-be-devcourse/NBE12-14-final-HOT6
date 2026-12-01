package com.back.nbe1214finalhot6.domain.cashback.demo;

import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletOpeningService;
import com.back.nbe1214finalhot6.setting.SettingKey;
import com.back.nbe1214finalhot6.setting.dto.SettingNoticeRequest;
import com.back.nbe1214finalhot6.setting.dto.SettingScheduleRequest;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingAdminService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로컬에서 운영자 화면의 지표를 확인할 수 있도록 데모 데이터를 한 번 만든다. 날짜는 실행한 날을 기준으로 계산한다.
 *
 * <p>{@code demo.init.enabled} 가 true 이고 비밀번호·PIN 이 있을 때만 동작한다(기본 false). {@code prod} 프로필에서는 빈으로 만들지
 * 않는다. 이용자·점주, 적립 기록, 월 예산이 하나도 없는 DB 에서만 만들고, 도중에 실패하면 전부 되돌린다. 운영자 계정은 만들지 않는다.
 */
@Slf4j
@Component
@Profile("!prod")
@EnableConfigurationProperties(DemoDataProperties.class)
@RequiredArgsConstructor
public class DemoInitData implements ApplicationRunner {

  /** 지난 적립 이력을 나눠 갖는 이용자 수. 한 사람의 달 적립액이 월 한도를 넘지 않게 넉넉히 둔다. */
  static final int HISTORY_USERS = 30;

  private final DemoDataProperties properties;
  private final UserRepository userRepository;
  private final MerchantRepository merchantRepository;
  private final WalletOpeningService walletOpeningService;
  private final PasswordEncoder passwordEncoder;
  private final OperatorSettingAdminService settingAdminService;
  private final DemoCashbackSeeder seeder;
  private final JdbcTemplate jdbc;
  private final Clock clock;

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    if (!properties.enabled()) {
      return;
    }
    if (!properties.hasCredentials()) {
      log.warn("데모 데이터를 만들지 않았습니다. DEMO_PASSWORD 와 DEMO_PIN 이 필요합니다");
      return;
    }
    properties.validate();
    if (!isEmpty()) {
      log.info("데모 데이터를 만들지 않았습니다. 이용자·점주, 적립 기록 또는 월 예산이 이미 있습니다");
      return;
    }

    List<Long> walletIds = createUsers(HISTORY_USERS + DemoCashbackSeeder.TODAY_AMOUNTS.size());
    createMerchant(1, "데모카페", true);
    createMerchant(2, "데모편의점", false);
    seeder.seed(walletIds.subList(0, HISTORY_USERS), walletIds.subList(HISTORY_USERS, walletIds.size()));
    scheduleLimitChange();
    log.info("데모 데이터를 만들었습니다. 이용자 demo-user1@demo.local 부터, 점주 demo-owner1@demo.local 부터");
  }

  private boolean isEmpty() {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select not exists (select 1 from users where role <> 'ADMIN')
              and not exists (select 1 from cashback_earning)
              and not exists (select 1 from cashback_monthly_budget)
            """,
            Boolean.class));
  }

  /** 지갑과 모의계좌까지 만든 이용자의 지갑 ID 를 만든 순서대로 돌려준다. */
  private List<Long> createUsers(int count) {
    String passwordHash = passwordEncoder.encode(properties.password());
    String pinHash = passwordEncoder.encode(properties.pin());
    List<Long> walletIds = new ArrayList<>(count);
    for (int i = 1; i <= count; i++) {
      User user =
          userRepository.save(
              User.create(
                  "데모이용자" + i,
                  "demo-user" + i + "@demo.local",
                  "0109000%04d".formatted(i),
                  passwordHash,
                  pinHash,
                  UserRole.USER));
      walletOpeningService.open(user.getId());
      walletIds.add(
          jdbc.queryForObject("select id from wallet where user_id = ?", Long.class, user.getId()));
    }
    return walletIds;
  }

  private void createMerchant(int number, String name, boolean cashbackEligible) {
    User owner =
        userRepository.save(
            User.create(
                "데모점주" + number,
                "demo-owner" + number + "@demo.local",
                "0109100%04d".formatted(number),
                passwordEncoder.encode(properties.password()),
                passwordEncoder.encode(properties.pin()),
                UserRole.OWNER));
    walletOpeningService.openOwner(owner.getId());
    merchantRepository.save(Merchant.create(owner.getId(), name, "서울시 데모로 " + number, cashbackEligible));
  }

  /** 운영자 화면의 "예약된 변경"과 홈 팝업이 보이도록 2주 뒤의 한도 변경을 예약하고 공지한다. */
  private void scheduleLimitChange() {
    LocalDate date = LocalDate.now(clock).plusDays(14);
    String day = date.getMonthValue() + "월 " + date.getDayOfMonth() + "일";
    settingAdminService.schedule(
        SettingKey.CASHBACK_USER_MONTHLY_LIMIT.name(),
        new SettingScheduleRequest(
            60_000L,
            date,
            new SettingNoticeRequest(
                day + "부터 월 적립 한도가 늘어나요",
                day + "부터 한 달에 받을 수 있는 캐시백이 50,000원에서 60,000원으로 늘어납니다.",
                true,
                date)));
  }
}
