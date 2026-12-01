package com.back.nbe1214finalhot6.domain.cashback.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 로컬 확인용 데모 데이터 설정. 비밀번호와 PIN 은 환경 변수({@code DEMO_PASSWORD}, {@code DEMO_PIN})로만 받는다.
 *
 * @param enabled 데모 데이터를 만들지 여부(기본 false)
 * @param password 데모 계정의 비밀번호
 * @param pin 데모 계정의 간편비밀번호
 */
@ConfigurationProperties("demo.init")
public record DemoDataProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("") String password,
    @DefaultValue("") String pin) {

  /** 비밀번호와 PIN 이 모두 있는지. 하나라도 비어 있으면 계정을 만들 수 없다. */
  public boolean hasCredentials() {
    return !password.isBlank() && !pin.isBlank();
  }

  /**
   * 회원가입과 같은 규칙인지 확인한다. 값은 메시지에 넣지 않는다.
   *
   * @throws IllegalStateException 규칙에 어긋날 때
   */
  public void validate() {
    if (!password.matches("^(?=.*[A-Za-z])(?=.*\\d)(?=.*[!@#%^&*])[A-Za-z\\d!@#%^&*]{8,15}$")) {
      throw new IllegalStateException("DEMO_PASSWORD 는 8~15자이며 영문, 숫자, 특수문자(!@#%^&*)를 포함해야 합니다");
    }
    if (!pin.matches("\\d{6}")) {
      throw new IllegalStateException("DEMO_PIN 은 숫자 6자리여야 합니다");
    }
  }

  @Override
  public String toString() {
    return "DemoDataProperties[enabled=" + enabled + "]";
  }
}
