package com.back.nbe1214finalhot6.domain.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 탈퇴 회원의 개인정보에 쓰는 키. 코드에 박지 않고 설정으로 받는다. 둘 다 Base64 로 적은 32바이트 값이다.
 *
 * @param dataKey 보관할 개인정보를 암호화하는 키. 운영에서는 환경 변수 WITHDRAWN_DATA_KEY. 잃으면 보관한 정보를 읽을 수 없다
 * @param hashKey 재가입 확인용 비교값을 만드는 키. 운영에서는 환경 변수 WITHDRAWN_HASH_KEY. 바꾸면 이전 탈퇴자를 알아볼 수 없다
 */
@ConfigurationProperties(prefix = "withdrawn")
public record WithdrawnDataProperties(String dataKey, String hashKey) {

  // 레코드의 기본 toString 은 모든 필드를 찍어서, 로그나 디버거로 키가 새지 않게 가린다
  @Override
  public String toString() {
    return "WithdrawnDataProperties[dataKey=****, hashKey=****]";
  }
}
