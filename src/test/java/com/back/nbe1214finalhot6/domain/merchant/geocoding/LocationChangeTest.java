package com.back.nbe1214finalhot6.domain.merchant.geocoding;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LocationChangeTest {

  private static final Location SEOUL = new Location(37.5, 126.9);

  @Test
  @DisplayName("유지는 어떤 주소에도 좌표를 반영하지 않는다")
  void 유지는_반영하지_않는다() {
    LocationChange change = LocationChange.keep();

    assertThat(change.apply()).isFalse();
    assertThat(change.appliesTo("인천광역시 남동구 1")).isFalse();
  }

  @Test
  @DisplayName("새 값은 기준 주소와 저장된 주소가 같을 때만 반영한다")
  void 새_값은_같은_주소에만_반영() {
    LocationChange change = LocationChange.set(SEOUL, "인천광역시 남동구 1");

    assertThat(change.appliesTo("인천광역시 남동구 1")).isTrue();
    assertThat(change.appliesTo("인천광역시 남동구 2")).isFalse();
  }

  @Test
  @DisplayName("저장된 주소의 앞뒤 공백은 무시하고 비교한다")
  void 저장된_주소의_공백은_무시() {
    LocationChange change = LocationChange.set(SEOUL, "인천광역시 남동구 1");

    assertThat(change.appliesTo("  인천광역시 남동구 1 ")).isTrue();
  }

  @Test
  @DisplayName("비우기는 좌표 없이 기준 주소가 같을 때만 반영한다")
  void 비우기는_같은_주소에만_반영() {
    LocationChange change = LocationChange.clear("인천광역시 남동구 1");

    assertThat(change.apply()).isTrue();
    assertThat(change.location()).isNull();
    assertThat(change.appliesTo("인천광역시 남동구 1")).isTrue();
    assertThat(change.appliesTo("다른 주소")).isFalse();
  }

  @Test
  @DisplayName("기준 주소가 없으면 반영하지 않는다")
  void 기준_주소가_없으면_반영하지_않는다() {
    LocationChange change = LocationChange.set(SEOUL, null);

    assertThat(change.appliesTo("인천광역시 남동구 1")).isFalse();
  }
}
