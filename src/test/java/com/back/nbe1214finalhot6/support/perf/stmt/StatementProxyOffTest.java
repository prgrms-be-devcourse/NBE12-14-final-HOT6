package com.back.nbe1214finalhot6.support.perf.stmt;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** 대조군: 설정을 넣어도 속성이 꺼져 있으면 아무것도 감싸지 않고 기록하지 않는다(실수로 켜 둬도 측정 실행이 오염되지 않는다). */
@Tag("perf")
@IntegrationTest
@Import(StatementProxyConfig.class)
class StatementProxyOffTest {

  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;

  @Test
  @DisplayName("속성이 꺼져 있으면 DataSource 는 그대로이고 기록도 없다")
  void 꺼져_있으면_그대로() {
    StatementCapture.begin();

    jdbc.queryForObject("select 1", Integer.class);

    assertThat(dataSource).isInstanceOf(HikariDataSource.class);
    assertThat(StatementRecorder.snapshot()).isEmpty();
  }
}
