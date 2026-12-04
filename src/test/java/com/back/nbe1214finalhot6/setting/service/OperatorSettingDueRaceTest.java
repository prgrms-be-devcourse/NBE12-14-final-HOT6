package com.back.nbe1214finalhot6.setting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.setting.SettingKey;
import com.back.nbe1214finalhot6.setting.entity.OperatorSettingSchedule;
import com.back.nbe1214finalhot6.setting.repository.OperatorSettingHistoryRepository;
import com.back.nbe1214finalhot6.setting.repository.OperatorSettingRepository;
import com.back.nbe1214finalhot6.setting.repository.OperatorSettingScheduleRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/** 적용일이 지난 예약을 반영하는 사이 다른 요청이 먼저 반영한 경우. 저장소 응답을 정해 둔 Mockito 로 재현한다. */
class OperatorSettingDueRaceTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 9, 0);

  private final OperatorSettingRepository settingRepository = mock(OperatorSettingRepository.class);
  private final OperatorSettingHistoryRepository historyRepository =
      mock(OperatorSettingHistoryRepository.class);
  private final OperatorSettingScheduleRepository scheduleRepository =
      mock(OperatorSettingScheduleRepository.class);
  private final OperatorSettingAdminService service =
      new OperatorSettingAdminService(
          settingRepository,
          historyRepository,
          scheduleRepository,
          mock(SettingChangeNotifier.class),
          Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul")));

  private OperatorSettingSchedule schedule(LocalDate effectiveDate) {
    return OperatorSettingSchedule.create(
        SettingKey.CASHBACK_USER_MONTHLY_LIMIT, 40_000L, effectiveDate, null, NOW);
  }

  private void stubHistoryPage() {
    given(historyRepository.findAll(any(Pageable.class))).willReturn(Page.empty());
  }

  // 목적: 지난 예약을 확인한 뒤 잠그고 읽었더니 이미 다른 요청이 지웠으면 반영하지 않고 넘어가는지 확인한다.
  @Test
  @DisplayName("잠근 뒤 예약이 이미 없으면 반영하지 않는다")
  void dueSchedule_goneAfterLock() {
    given(scheduleRepository.findById(any())).willReturn(Optional.of(schedule(LocalDate.of(2026, 11, 18))));
    given(scheduleRepository.findWithLockBySettingKey(any())).willReturn(Optional.empty());
    stubHistoryPage();

    assertThat(service.history(0, 10).content()).isEmpty();

    verify(scheduleRepository, never()).delete(any());
  }

  // 목적: 잠그고 읽은 예약이 아직 적용일 전이면(그 사이 새 예약으로 바뀜) 반영하지 않는지 확인한다.
  @Test
  @DisplayName("잠근 뒤 예약이 아직 적용일 전이면 반영하지 않는다")
  void dueSchedule_replacedAfterLock() {
    given(scheduleRepository.findById(any())).willReturn(Optional.of(schedule(LocalDate.of(2026, 11, 18))));
    given(scheduleRepository.findWithLockBySettingKey(any()))
        .willReturn(Optional.of(schedule(LocalDate.of(2026, 12, 1))));
    stubHistoryPage();

    assertThat(service.history(0, 10).content()).isEmpty();

    verify(scheduleRepository, never()).delete(any());
  }
}
