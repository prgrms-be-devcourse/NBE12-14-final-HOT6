package com.back.nbe1214finalhot6.domain.settlement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SettlementBatchExecutorTest {

  private final List<Integer> items = IntStream.range(0, 100).boxed().toList();

  @Test
  @DisplayName("여러 스레드로 나눠도 모든 항목을 한 번씩 처리하고 끝난 뒤 돌아온다")
  void 모든_항목을_한번씩_처리() {
    List<Integer> done = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    new SettlementBatchExecutor(4).forEach(items, done::add);

    assertThat(done).containsExactlyInAnyOrderElementsOf(items);
  }

  @Test
  @DisplayName("여러 배치가 겹쳐도 동시에 처리하는 항목은 스레드 수를 넘지 않는다")
  void 겹친_배치도_동시_처리_수_제한() throws Exception {
    SettlementBatchExecutor executor = new SettlementBatchExecutor(4);
    AtomicInteger running = new AtomicInteger();
    AtomicInteger max = new AtomicInteger();
    Consumer<Integer> work =
        item -> {
          max.accumulateAndGet(running.incrementAndGet(), Math::max);
          try {
            Thread.sleep(2);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          running.decrementAndGet();
        };

    try (ExecutorService callers = Executors.newFixedThreadPool(3)) {
      for (int i = 0; i < 3; i++) {
        callers.submit(() -> executor.forEach(items, work));
      }
    }

    assertThat(max.get()).isLessThanOrEqualTo(4);
  }

  @Test
  @DisplayName("스레드가 1이면 부른 스레드에서 실행한다")
  void 스레드가_하나면_현재_스레드() {
    Set<Thread> used = ConcurrentHashMap.newKeySet();

    new SettlementBatchExecutor(1).forEach(items, item -> used.add(Thread.currentThread()));

    assertThat(used).containsExactly(Thread.currentThread());
  }

  @Test
  @DisplayName("작업이 잡지 않은 예외는 호출한 쪽에 알린다")
  void 잡지_않은_예외는_전달() {
    assertThatThrownBy(
            () ->
                new SettlementBatchExecutor(4)
                    .forEach(
                        items,
                        item -> {
                          throw new IllegalArgumentException("실패");
                        }))
        .hasRootCauseInstanceOf(IllegalArgumentException.class);
  }
}
