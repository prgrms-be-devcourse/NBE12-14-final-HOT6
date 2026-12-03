package com.back.nbe1214finalhot6.domain.settlement.service;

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
 * <p>스레드 하나가 DB 연결 하나를 쓰므로 커넥션 풀(10)에서 사용자 요청 몫이 남게 정한다. 1이면 부른 스레드에서 차례로 실행한다.
 */
@Component
public class SettlementBatchExecutor {

  private final int threads;

  public SettlementBatchExecutor(@Value("${settlement.batch.threads:4}") int threads) {
    this.threads = threads;
  }

  public <T> void forEach(Collection<T> items, Consumer<T> action) {
    if (threads <= 1 || items.size() <= 1) {
      items.forEach(action);
      return;
    }
    try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures =
          items.stream().<Future<?>>map(item -> executor.submit(() -> action.accept(item))).toList();
      for (Future<?> future : futures) {
        future.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("정산 배치가 중단되었습니다", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("정산 배치 처리에 실패했습니다", e.getCause());
    }
  }
}
