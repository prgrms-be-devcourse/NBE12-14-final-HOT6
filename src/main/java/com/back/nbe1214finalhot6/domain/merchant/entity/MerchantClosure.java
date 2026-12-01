package com.back.nbe1214finalhot6.domain.merchant.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 가맹점 해지 기록. 가맹점당 한 건이다. 신청을 철회할 수 없으므로 지우지 않고, 해지가 끝난 시각만 한 번 채운다. */
@Entity
@Table(name = "merchant_closure")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MerchantClosure {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "merchant_id", nullable = false, unique = true)
  private Long merchantId;

  @Column(name = "requested_at", nullable = false, updatable = false)
  private LocalDateTime requestedAt;

  // 해지 정산이 끝나 CLOSED 가 된 시각. 해지 진행 중이거나, 이 값을 남기기 전에 해지한 가맹점은 null
  @Column(name = "closed_at")
  private LocalDateTime closedAt;

  private MerchantClosure(Long merchantId, LocalDateTime requestedAt) {
    this.merchantId = merchantId;
    this.requestedAt = requestedAt;
  }

  public static MerchantClosure create(Long merchantId, LocalDateTime requestedAt) {
    return new MerchantClosure(merchantId, requestedAt);
  }
}
