package com.back.nbe1214finalhot6.domain.merchant;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosure;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.geocoding.Location;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.merchant.scheduler.MerchantRetentionScheduler;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementProcessor;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementProcessor.Outcome;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantRetention;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.transaction.annotation.Transactional;

/**
 * 해지가 끝난 시각이 남는지, 그 시각부터 5년이 지난 가맹점만 이름·주소·좌표가 지워지는지 실제 DB 로 확인한다.
 *
 * <p>다른 테스트가 남긴 해지 기록에 걸리지 않도록 해지 시각을 테스트 시계의 시작보다 훨씬 앞에 둔다. 테스트 전체를 한 트랜잭션으로 감싸서(끝나면 롤백)
 * 따로 정리하지 않는다.
 */
@IntegrationTest
@Transactional
class MerchantRetentionFlowTest {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final LocalDateTime REQUESTED_AT = LocalDateTime.of(2019, 3, 4, 10, 0);
  private static final LocalDateTime CLOSED_AT = LocalDateTime.of(2019, 3, 7, 14, 0);
  private static final Location LOCATION = new Location(37.5, 127.0);

  @Autowired MerchantRepository merchantRepository;
  @Autowired MerchantClosureRepository closureRepository;
  @Autowired MerchantRetention retention;
  @Autowired MerchantClosureSettlementProcessor processor;
  @Autowired MerchantRetentionScheduler retentionScheduler;
  @Autowired ScheduledTaskHolder scheduledTasks;
  @Autowired MutableClock clock;

  @Test
  @DisplayName("해지가 끝난 지 5년이 되면 이름·주소·좌표만 지운다(신청한 지 5년이 지났어도 그 전에는 남긴다)")
  void anonymizeAfterFiveYears() {
    long merchantId = save(9_821L, MerchantStatus.CLOSED, REQUESTED_AT, CLOSED_AT);

    set(CLOSED_AT.plusYears(5).minusSeconds(1));
    assertThat(retention.anonymizeExpired()).isZero();
    assertUntouched(merchantId);

    set(CLOSED_AT.plusYears(5));
    assertThat(retention.anonymizeExpired()).isEqualTo(1);

    Merchant merchant = find(merchantId);
    assertThat(merchant.getName()).isEqualTo("해지가맹점" + merchantId);
    assertThat(merchant.getAddress()).isEmpty();
    assertThat(merchant.getLatitude()).isNull();
    assertThat(merchant.getLongitude()).isNull();
    assertThat(merchant.getOwnerId()).isEqualTo(9_821L);
    assertThat(merchant.getStatus()).isEqualTo(MerchantStatus.CLOSED);
    assertThat(merchant.isCashbackEligible()).isTrue();
    assertThat(closureRepository.findAll())
        .anyMatch(closure -> closure.getMerchantId() == merchantId);
    assertThat(retention.anonymizeExpired()).isZero();
  }

  @Test
  @DisplayName("영업 중이거나 해지 진행 중이거나 5년이 안 된 가맹점은 그대로다")
  void keepOthers() {
    long active = save(9_831L, MerchantStatus.ACTIVE, null, null);
    long closing = save(9_832L, MerchantStatus.CLOSING, REQUESTED_AT, null);
    long recent = save(9_833L, MerchantStatus.CLOSED, REQUESTED_AT, CLOSED_AT.plusYears(1));

    set(REQUESTED_AT.plusYears(5).plusMonths(1));

    assertThat(retention.anonymizeExpired()).isZero();
    assertUntouched(active);
    assertUntouched(closing);
    assertUntouched(recent);
  }

  // 해지 완료 가맹점도 수정 API 가 막히지 않아, 지운 뒤 이름만 다시 채워질 수 있다
  @Test
  @DisplayName("지운 뒤에 이름이 다시 채워지면 다음 실행에서 다시 지운다")
  void anonymizeAgainWhenRefilled() {
    long merchantId = save(9_841L, MerchantStatus.CLOSED, REQUESTED_AT, CLOSED_AT);
    set(CLOSED_AT.plusYears(5));
    retention.anonymizeExpired();
    find(merchantId).update("다시 채운 이름", null);

    retentionScheduler.anonymize();

    assertThat(find(merchantId).getName()).isEqualTo("해지가맹점" + merchantId);
  }

  @Test
  @DisplayName("해지 완료 시각이 없는 예전 기록은 신청 시각부터 센다")
  void useRequestedAtWhenClosedAtMissing() {
    long merchantId = save(9_851L, MerchantStatus.CLOSED, REQUESTED_AT, null);

    set(REQUESTED_AT.plusYears(5).minusSeconds(1));
    assertThat(retention.anonymizeExpired()).isZero();

    set(REQUESTED_AT.plusYears(5));
    assertThat(retention.anonymizeExpired()).isEqualTo(1);
    assertThat(find(merchantId).getAddress()).isEmpty();
  }

  @Test
  @DisplayName("해지 정산이 끝나면 완료 시각이 남고, 다시 실행해도 바뀌지 않는다")
  void settlementRecordsClosedAt() {
    long merchantId = save(9_861L, MerchantStatus.CLOSING, REQUESTED_AT, null);
    set(CLOSED_AT);

    assertThat(processor.settleOne(merchantId, REQUESTED_AT.toLocalDate()))
        .isEqualTo(Outcome.CLOSED);
    set(CLOSED_AT.plusDays(1));
    assertThat(processor.settleOne(merchantId, REQUESTED_AT.toLocalDate()))
        .isEqualTo(Outcome.ALREADY);

    MerchantClosure closure = closureRepository.findByMerchantId(merchantId).orElseThrow();
    assertThat(closure.getClosedAt()).isEqualTo(CLOSED_AT);
    assertThat(closure.getRequestedAt()).isEqualTo(REQUESTED_AT);
  }

  @Test
  @DisplayName("익명화는 매일 한국 시간 낮 12시로 등록된다")
  void scheduledAtNoon() {
    Instant morning = LocalDateTime.of(2027, 1, 1, 9, 0).atZone(KST).toInstant();

    assertThat(scheduledTasks.getScheduledTasks())
        .map(ScheduledTask::getTask)
        .filteredOn(task -> task.toString().endsWith("MerchantRetentionScheduler.anonymize"))
        .singleElement()
        .isInstanceOfSatisfying(
            CronTask.class,
            task ->
                assertThat(
                        task.getTrigger()
                            .nextExecution(new SimpleTriggerContext(Clock.fixed(morning, KST))))
                    .isEqualTo(LocalDateTime.of(2027, 1, 1, 12, 0).atZone(KST).toInstant()));
  }

  private long save(
      long ownerId, MerchantStatus status, LocalDateTime requestedAt, LocalDateTime closedAt) {
    long id =
        merchantRepository
            .saveAndFlush(Merchant.create(ownerId, "동네 가게", "서울시 어딘가 1", true, LOCATION))
            .getId();
    if (status != MerchantStatus.ACTIVE) {
      merchantRepository.updateStatusIfCurrent(id, MerchantStatus.ACTIVE, MerchantStatus.CLOSING);
      closureRepository.saveAndFlush(MerchantClosure.create(id, requestedAt));
    }
    if (status == MerchantStatus.CLOSED) {
      merchantRepository.updateStatusIfCurrent(id, MerchantStatus.CLOSING, MerchantStatus.CLOSED);
    }
    if (closedAt != null) {
      closureRepository.markClosed(id, closedAt);
    }
    return id;
  }

  private void assertUntouched(long merchantId) {
    Merchant merchant = find(merchantId);
    assertThat(merchant.getName()).isEqualTo("동네 가게");
    assertThat(merchant.getAddress()).isEqualTo("서울시 어딘가 1");
    assertThat(merchant.getLatitude()).isEqualTo(37.5);
    assertThat(merchant.getLongitude()).isEqualTo(127.0);
  }

  private Merchant find(long merchantId) {
    return merchantRepository.findById(merchantId).orElseThrow();
  }

  private void set(LocalDateTime now) {
    clock.set(now.atZone(KST).toInstant());
  }
}
