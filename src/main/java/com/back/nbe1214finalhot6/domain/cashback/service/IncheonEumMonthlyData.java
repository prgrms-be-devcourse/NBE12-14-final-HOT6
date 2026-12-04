package com.back.nbe1214finalhot6.domain.cashback.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 인천e음의 월별 결제금액. 출처는 고정 파일 {@value #PATH} 의 머리말에 적는다. */
@Component
class IncheonEumMonthlyData {

  static final String PATH = "cashback/incheon-eum-monthly.csv";

  /**
   * @param days 그 달의 날 수
   * @param paymentTotal 결제금액 합계
   * @param rateNote 당시 요율. 확인하지 못한 달은 null
   */
  record Month(int days, long paymentTotal, String rateNote) {}

  private final Map<YearMonth, Month> months = load(PATH);

  Optional<Month> find(YearMonth month) {
    return Optional.ofNullable(months.get(month));
  }

  static Map<YearMonth, Month> load(String path) {
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8))) {
      Map<YearMonth, Month> result = new HashMap<>();
      reader
          .lines()
          .filter(line -> !line.isBlank() && !line.startsWith("#") && !line.startsWith("month,"))
          .forEach(
              line -> {
                String[] v = line.split(",", -1);
                result.put(
                    YearMonth.parse(v[0]),
                    new Month(
                        Integer.parseInt(v[1]),
                        Long.parseLong(v[2]),
                        v[3].isEmpty() ? null : v[3]));
              });
      return Map.copyOf(result);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
