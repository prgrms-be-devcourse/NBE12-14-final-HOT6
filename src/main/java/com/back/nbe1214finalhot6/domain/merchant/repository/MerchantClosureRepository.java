package com.back.nbe1214finalhot6.domain.merchant.repository;

import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantClosure;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MerchantClosureRepository extends JpaRepository<MerchantClosure, Long> {

  Optional<MerchantClosure> findByMerchantId(Long merchantId);

  // 해지가 끝난 시각을 남긴다. 신청 기록이 없으면 0건이다
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update MerchantClosure c set c.closedAt = :closedAt where c.merchantId = :merchantId")
  int markClosed(@Param("merchantId") Long merchantId, @Param("closedAt") LocalDateTime closedAt);
}
