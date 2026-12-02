package com.back.nbe1214finalhot6.support.perf.stmt;

import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Event;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder.Kind;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * 문장 계측 설정. {@code @Import(StatementProxyConfig.class)} 를 테스트에 붙이고 {@code perf.proxy=true} 로 켜면, 앱의
 * {@code DataSource} 를 감싸 모든 SQL 과 트랜잭션 경계를 {@link StatementRecorder} 에 쌓는다. 속성이 꺼져 있으면 아무것도 감싸지 않는다.
 *
 * <p>켜는 방법: {@code ./gradlew perfTest -PperfProxy=true} 또는 테스트의 {@code @TestPropertySource(properties =
 * "perf.proxy=true")}. 측정 브랜치에서만 쓰고 TPS·지연을 재는 실행과는 따로 돌린다(오버헤드).
 *
 * <p>감싸면 {@code DataSource} 빈이 {@code HikariDataSource} 가 아니게 되므로, 풀을 읽을 때는 {@code unwrap} 을 쓴다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class StatementProxyConfig {

  @Bean
  static BeanPostProcessor statementProxyPostProcessor() {
    return new Wrapper();
  }

  static final class Wrapper implements BeanPostProcessor, EnvironmentAware {

    private boolean enabled;

    @Override
    public void setEnvironment(Environment environment) {
      this.enabled = environment.getProperty("perf.proxy", Boolean.class, false);
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
      if (enabled && bean instanceof DataSource dataSource && !(bean instanceof ProxyDataSource)) {
        return wrap(dataSource);
      }
      return bean;
    }
  }

  /** 풀 하나를 감싼 프록시. 테스트에서 직접 쓸 수도 있다. */
  public static DataSource wrap(DataSource dataSource) {
    return ProxyDataSourceBuilder.create(dataSource)
        .name("perf-stmt")
        .listener(new QueryRecorder())
        .methodListener(new TransactionBoundaryRecorder())
        .build();
  }

  /** 문장 하나의 시작~끝을 나노초로 잰다. datasource-proxy 의 소요 시간은 밀리초 단위라 직접 잰다. */
  static final class QueryRecorder implements QueryExecutionListener {

    private final ThreadLocal<Deque<Long>> starts = ThreadLocal.withInitial(ArrayDeque::new);

    @Override
    public void beforeQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
      starts.get().push(System.nanoTime());
    }

    @Override
    public void afterQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
      long end = System.nanoTime();
      Long start = starts.get().poll();
      if (start == null) {
        return;
      }
      for (QueryInfo query : queryInfoList) {
        Event event =
            new Event(
                Long.parseLong(String.valueOf(executionInfo.getConnectionId())),
                Thread.currentThread().getName(),
                Kind.SQL,
                start,
                end,
                query.getQuery());
        StatementRecorder.record(event);
        LockedRowCounter.noteStatement(TxAnalyzer.stmt(event));
      }
    }
  }

  /** setAutoCommit(false) / commit / rollback 의 시작~끝을 기록한다. 다른 연결 메서드는 무시한다. */
  static final class TransactionBoundaryRecorder implements MethodExecutionListener {

    private static final Set<String> METHODS = Set.of("setAutoCommit", "commit", "rollback", "getConnection");

    private final ThreadLocal<Deque<Long>> starts = ThreadLocal.withInitial(ArrayDeque::new);

    private static boolean relevant(MethodExecutionContext context) {
      String name = context.getMethod().getName();
      if (!METHODS.contains(name)) {
        return false;
      }
      // getConnection 은 DataSource 의 것만 쓴다(Statement.getConnection 등은 제외)
      return !"getConnection".equals(name) || context.getTarget() instanceof DataSource;
    }

    @Override
    public void beforeMethod(MethodExecutionContext context) {
      if (!relevant(context)) {
        return;
      }
      String name = context.getMethod().getName();
      if ("commit".equals(name) && context.getTarget() instanceof java.sql.Connection connection) {
        LockedRowCounter.countBeforeCommit(connection);
      }
      starts.get().push(System.nanoTime());
    }

    @Override
    public void afterMethod(MethodExecutionContext context) {
      if (!relevant(context)) {
        return;
      }
      String name = context.getMethod().getName();
      long end = System.nanoTime();
      Long start = starts.get().poll();
      if (start == null) {
        return;
      }
      if ("commit".equals(name) || "rollback".equals(name)) {
        LockedRowCounter.reset();
      }
      if ("getConnection".equals(name)) {
        // 풀에서 연결을 빌린 시간. 연결 번호는 아직 없다
        StatementRecorder.record(
            new Event(-1, Thread.currentThread().getName(), Kind.ACQUIRE, start, end, null));
        return;
      }
      Kind kind;
      if ("commit".equals(name)) {
        kind = Kind.COMMIT;
      } else if ("rollback".equals(name)) {
        kind = Kind.ROLLBACK;
      } else {
        Object[] args = context.getMethodArgs();
        boolean beginsTransaction = args != null && args.length == 1 && Boolean.FALSE.equals(args[0]);
        if (!beginsTransaction) {
          return; // setAutoCommit(true) 는 트랜잭션이 끝난 뒤 연결을 되돌리는 호출이다
        }
        LockedRowCounter.reset();
        kind = Kind.BEGIN;
      }
      StatementRecorder.record(
          new Event(
              Long.parseLong(String.valueOf(context.getConnectionInfo().getConnectionId())),
              Thread.currentThread().getName(),
              kind,
              start,
              end,
              null));
    }
  }
}
