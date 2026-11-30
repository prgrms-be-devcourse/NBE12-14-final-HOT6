package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.domain.auth.config.WithdrawnDataProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 탈퇴 회원의 개인정보를 다룬다.
 *
 * <ul>
 *   <li>{@link #encrypt}: 보관용 암호화(AES-256-GCM). 값마다 IV 를 새로 만들어 앞에 붙인다. 같은 값도 결과가 매번 다르다
 *   <li>{@link #hash}: 재가입 확인용 비교값(HMAC-SHA256). 같은 값이면 결과가 같고 원래 값으로 되돌릴 수 없다
 * </ul>
 */
@Component
@EnableConfigurationProperties(WithdrawnDataProperties.class)
public class PersonalDataCipher {

  private static final String CIPHER = "AES/GCM/NoPadding";
  private static final String MAC = "HmacSHA256";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecretKeySpec dataKey;
  private final SecretKeySpec hashKey;
  private final SecureRandom random = new SecureRandom();

  public PersonalDataCipher(WithdrawnDataProperties properties) {
    this.dataKey = new SecretKeySpec(decode(properties.dataKey(), "WITHDRAWN_DATA_KEY"), "AES");
    this.hashKey = new SecretKeySpec(decode(properties.hashKey(), "WITHDRAWN_HASH_KEY"), MAC);
  }

  public String encrypt(String plain) {
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    byte[] encrypted = run(Cipher.ENCRYPT_MODE, iv, plain.getBytes(StandardCharsets.UTF_8));
    ByteBuffer joined = ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted);
    return Base64.getEncoder().encodeToString(joined.array());
  }

  public String decrypt(String encrypted) {
    ByteBuffer joined = ByteBuffer.wrap(Base64.getDecoder().decode(encrypted));
    byte[] iv = new byte[IV_BYTES];
    joined.get(iv);
    byte[] body = new byte[joined.remaining()];
    joined.get(body);
    return new String(run(Cipher.DECRYPT_MODE, iv, body), StandardCharsets.UTF_8);
  }

  public String hash(String value) {
    try {
      Mac mac = Mac.getInstance(MAC);
      mac.init(hashKey);
      return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("비교값을 만들지 못했습니다", e);
    }
  }

  private byte[] run(int mode, byte[] iv, byte[] input) {
    try {
      Cipher cipher = Cipher.getInstance(CIPHER);
      cipher.init(mode, dataKey, new GCMParameterSpec(TAG_BITS, iv));
      return cipher.doFinal(input);
    } catch (GeneralSecurityException e) {
      // 값은 메시지에 넣지 않는다
      throw new IllegalStateException("개인정보를 암호화하거나 풀지 못했습니다", e);
    }
  }

  // 키 값은 메시지에 넣지 않는다. 시작이 실패했을 때 무엇을 해야 하는지만 알려준다
  private static byte[] decode(String key, String name) {
    byte[] bytes = null;
    if (key != null) {
      try {
        bytes = Base64.getDecoder().decode(key.strip());
      } catch (IllegalArgumentException e) {
        bytes = null;
      }
    }
    if (bytes == null || bytes.length != KEY_BYTES) {
      throw new IllegalStateException(
          "환경 변수 "
              + name
              + " 은 Base64 로 적은 32바이트 값이어야 합니다 (만들기: openssl rand -base64 32, README 참고)");
    }
    return bytes;
  }
}
