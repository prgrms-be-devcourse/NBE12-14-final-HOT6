package com.back.nbe1214finalhot6.domain.settlement.service;

import jakarta.annotation.PreDestroy;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 정산 배치의 가맹점별 처리를 정해진 수의 스레드로 나눠 실행하고 모두 끝날 때까지 기다린다. 항목마다 별도 트랜잭션이어야 하고, 항목의 실패 처리는 작업 안에서 한다.
 *
 * <p>스레드 풀은 하나를 모든 배치가 나눠 쓴다. 배치가 겹쳐 실행돼도 동시에 처리하는 항목은 정해진 수를 넘지 않아, 커넥션 풀(10)에서 사용자 요청 몫이 남는다. 겹친 배치는 차례를 기다린다. 1이면 부른 스레드에서
 * 차례로 실행한다. 작업 안에서 이 실행기를 다시 부르면 서로 기다리다 멈출 수 있어 부르지 않는다.
 */
@Component
public class SettlementBatchExecutor {

  private final int threads;
  private final ExecutorService executor;

  public SettlementBatchExecutor(@Value("${settlement.batch.threads:4}") int threads) {
    this.threads = threads;
    this.executor = threads > 1 ? Executors.newFixedThreadPool(threads) : null;
  }

  public <T> void forEach(Collection<T> items, Consumer<T> action) {
    if (executor == null || items.size() <= 1) {
      items.forEach(action);
      return;
    }
    List<Future<?>> futures =
        items.stream().<Future<?>>map(item -> executor.submit(() -> action.accept(item))).toList();
    Throwable failure = null;
    for (Future<?> future : futures) {
      try {
        future.get();
      } catch (InterruptedException e) {
        futures.forEach(remaining -> remaining.cancel(false));
        Thread.currentThread().interrupt();
        throw new IllegalStateException("정산 배치가 중단되었습니다", e);
      } catch (ExecutionException e) {
        // 남은 항목이 끝날 때까지 기다린 뒤 알린다
        failure = failure == null ? e.getCause() : failure;
      }
    }
    if (failure != null) {
      throw new IllegalStateException("정산 배치 처리에 실패했습니다", failure);
    }
  }

  @PreDestroy
  void close() {
    if (executor != null) {
      executor.close();
    }
  }
}
