package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.UncheckedIOException;
import java.time.YearMonth;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 인천e음 월별 자료 파일 읽기. 주석·빈 줄·머리줄을 건너뛰고 요율 없는 달은 null 로 읽는다. */
class IncheonEumMonthlyDataTest {

  // 목적: 주석, 빈 줄, 머리줄은 건너뛰고 값이 있는 줄만 읽으며 요율 설명이 비면 null 인지 확인한다.
  @Test
  @DisplayName("주석과 빈 줄을 건너뛰고 월별 값을 읽는다")
  void load_skipsCommentsAndBlankLines() {
    Map<YearMonth, IncheonEumMonthlyData.Month> months =
        IncheonEumMonthlyData.load("cashback/incheon-sample.csv");

    assertThat(months).hasSize(2);
    assertThat(months.get(YearMonth.of(2020, 2)))
        .isEqualTo(new IncheonEumMonthlyData.Month(29, 1000L, null));
    assertThat(months.get(YearMonth.of(2020, 3)).rateNote()).isEqualTo("10%");
  }

  // 목적: 자료 파일이 없으면 조용히 비우지 않고 시작 때 실패하는지 확인한다.
  @Test
  @DisplayName("자료 파일이 없으면 읽기 오류로 실패한다")
  void load_missingFile() {
    assertThatThrownBy(() -> IncheonEumMonthlyData.load("cashback/no-such-file.csv"))
        .isInstanceOf(UncheckedIOException.class);
  }
}
