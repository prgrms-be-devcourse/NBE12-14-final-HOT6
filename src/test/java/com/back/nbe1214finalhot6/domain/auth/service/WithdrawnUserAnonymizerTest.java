package com.back.nbe1214finalhot6.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@IntegrationTest
class WithdrawnUserAnonymizerTest {

  @Autowired WithdrawnUserAnonymizer anonymizer;
  @Autowired UserRepository userRepository;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;

  private Long userId;

  @AfterEach
  void cleanUp() {
    jdbcTemplate.update("delete from users where id = ?", userId);
  }

  // 회원을 읽은 뒤 다른 요청의 탈퇴가 먼저 반영된 상황을 만든다
  @Test
  @DisplayName("그 사이 이미 탈퇴한 회원이면 AUTH-004 이고 보관 정보를 남기지 않는다")
  void alreadyWithdrawn() {
    userId =
        userRepository
            .saveAndFlush(
                User.create("홍길동", "gone@devpay.com", "01077770001", "pw", "pin", UserRole.USER))
            .getId();

    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    tx -> {
                      User user = userRepository.findById(userId).orElseThrow();
                      jdbcTemplate.update(
                          "update users set status = 'WITHDRAWN' where id = ?", userId);
                      anonymizer.withdraw(user, LocalDateTime.of(2027, 1, 1, 10, 0));
                    }))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.WITHDRAWN_USER));

    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from withdrawn_user_archive where user_id = ?",
                Integer.class,
                userId))
        .isZero();
  }
}
