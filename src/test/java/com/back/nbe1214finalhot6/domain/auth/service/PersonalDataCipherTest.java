package com.back.nbe1214finalhot6.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.domain.auth.config.WithdrawnDataProperties;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PersonalDataCipherTest {

  private static final String DATA_KEY = key("unit-test-withdrawn-data-key-001");
  private static final String HASH_KEY = key("unit-test-withdrawn-hash-key-001");

  private final PersonalDataCipher cipher = cipher(DATA_KEY, HASH_KEY);

  @Test
  @DisplayName("암호화한 값은 같은 키로 풀면 원래 값이고, 같은 값도 매번 다른 암호문이 된다")
  void encryptAndDecrypt() {
    String first = cipher.encrypt("홍길동");
    String second = cipher.encrypt("홍길동");

    assertThat(first).isNotEqualTo(second).doesNotContain("홍길동");
    assertThat(cipher.decrypt(first)).isEqualTo("홍길동");
    assertThat(cipher.decrypt(second)).isEqualTo("홍길동");
  }

  @Test
  @DisplayName("다른 키로는 암호문을 풀 수 없다")
  void otherKeyCannotDecrypt() {
    String encrypted = cipher.encrypt("01012345678");
    PersonalDataCipher other = cipher(key("unit-test-withdrawn-data-key-002"), HASH_KEY);

    assertThatThrownBy(() -> other.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("비교값은 같은 값이면 같고, 값이나 키가 다르면 다르다")
  void hash() {
    assertThat(cipher.hash("a@devpay.com"))
        .hasSize(64)
        .isEqualTo(cipher.hash("a@devpay.com"))
        .isNotEqualTo(cipher.hash("b@devpay.com"))
        .isNotEqualTo(
            cipher(DATA_KEY, key("unit-test-withdrawn-hash-key-002")).hash("a@devpay.com"));
  }

  // 목적: 키를 빠뜨렸거나 형식이 틀리면 시작할 때 실패하고, 메시지에 키 값이 담기지 않는지 확인한다.
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "fake-base64-32-byte-data-key", "c2hvcnQ="})
  @DisplayName("키가 없거나 Base64 32바이트가 아니면 만들 수 없다")
  void invalidKey(String invalid) {
    assertThatThrownBy(() -> cipher(invalid, HASH_KEY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("WITHDRAWN_DATA_KEY");
    assertThatThrownBy(() -> cipher(DATA_KEY, invalid))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("WITHDRAWN_HASH_KEY")
        .hasMessageNotContaining(DATA_KEY);
  }

  // 목적: 잘못 넣은 키(진짜 키를 틀리게 적은 값일 수 있다)가 오류 메시지와 원인 예외를 통해 서버 로그에 남지 않는지 확인한다.
  @ParameterizedTest
  @ValueSource(strings = {"fake-base64-32-byte-data-key", "c2hvcnQ="})
  @DisplayName("잘못 넣은 키 값은 오류에 담기지 않는다")
  void invalidKeyIsNotExposed(String invalid) {
    assertThatThrownBy(() -> cipher(invalid, HASH_KEY))
        .hasMessageNotContaining(invalid)
        .hasNoCause();
    assertThatThrownBy(() -> cipher(DATA_KEY, invalid))
        .hasMessageNotContaining(invalid)
        .hasNoCause();
  }

  @Test
  @DisplayName("설정값을 문자열로 바꿔도 키는 드러나지 않는다")
  void keysAreMasked() {
    assertThat(new WithdrawnDataProperties(DATA_KEY, HASH_KEY).toString())
        .doesNotContain(DATA_KEY, HASH_KEY);
  }

  private static String key(String thirtyTwoBytes) {
    return Base64.getEncoder().encodeToString(thirtyTwoBytes.getBytes());
  }

  private static PersonalDataCipher cipher(String dataKey, String hashKey) {
    return new PersonalDataCipher(new WithdrawnDataProperties(dataKey, hashKey));
  }
}
