package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CashbackPolicyRepositoryOverlapTest {

  private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 0, 0);
  private static final LocalDateTime END = LocalDateTime.of(2026, 12, 31, 0, 0);

  // 목적: 종료가 없는 구간은 아주 먼 미래를 종료로 보고 겹침을 묻고, 종료가 있으면 그 값을 쓰는지 확인한다.
  @Test
  @DisplayName("종료가 없으면 먼 미래를 종료로 보고 겹침을 확인한다")
  void existsOverlapping_nullEnd() {
    CashbackPolicyRepository repository = mock(CashbackPolicyRepository.class);
    doCallRealMethod().when(repository).existsOverlapping(START, null);
    doCallRealMethod().when(repository).existsOverlapping(START, END);
    given(repository.existsOverlapping(START, CashbackPolicyRepository.FAR_FUTURE, CashbackPolicyRepository.FAR_FUTURE))
        .willReturn(true);
    given(repository.existsOverlapping(START, END, CashbackPolicyRepository.FAR_FUTURE))
        .willReturn(false);

    assertThat(repository.existsOverlapping(START, null)).isTrue();
    assertThat(repository.existsOverlapping(START, END)).isFalse();
  }
}
