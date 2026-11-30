package com.back.nbe1214finalhot6.domain.merchant.repository;

import com.back.nbe1214finalhot6.domain.merchant.entity.Merchant;
import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MerchantRepository extends JpaRepository<Merchant, Long> {

  // 이름 검색은 영업 중인 가맹점만 보여 준다
  Page<Merchant> findByStatusAndNameContainingIgnoreCase(
      MerchantStatus status, String name, Pageable pageable);

  // 해당 상태의 가맹점을 오래된 순으로 읽는다. 해지 정산이 CLOSING 가맹점을 모을 때 쓴다
  List<Merchant> findByStatusOrderByIdAsc(MerchantStatus status);

  // 점주의 가맹점 조회. 점주당 하나만 허용(유일 제약)
  Optional<Merchant> findByOwnerId(Long ownerId);

  // 점주의 가맹점 상태만 읽는다. 가맹점이 없으면 비어 있다
  @Query("select m.status from Merchant m where m.ownerId = :ownerId")
  Optional<MerchantStatus> findStatusByOwnerId(@Param("ownerId") Long ownerId);

  boolean existsByOwnerId(Long ownerId);

  // 현재 상태가 from 일 때만 to 로 바꾼다. 해지 신청이 동시에 와도 한 번만 반영된다
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update Merchant m set m.status = :to where m.id = :id and m.status = :from")
  int updateStatusIfCurrent(
      @Param("id") Long id, @Param("from") MerchantStatus from, @Param("to") MerchantStatus to);

  // 해지 완료이고 해지가 끝난 시각(남아 있지 않으면 신청 시각)이 limit 이전(같은 시각 포함)인 가맹점의 이름을 prefix+번호로 바꾸고 주소와 좌표를 비운다.
  // 이미 비운 가맹점은 세지 않는다. 행과 owner_id 는 남아 결제·정산 기록이 이어지고 같은 점주는 다시 등록할 수 없다
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Merchant m set m.name = concat(:prefix, cast(m.id as string)), m.address = '',"
          + " m.latitude = null, m.longitude = null"
          + " where m.status = :closed"
          + " and (m.name <> concat(:prefix, cast(m.id as string)) or m.address <> ''"
          + " or m.latitude is not null or m.longitude is not null)"
          + " and exists (select 1 from MerchantClosure c"
          + " where c.merchantId = m.id and coalesce(c.closedAt, c.requestedAt) <= :limit)")
  int anonymizeClosedBefore(
      @Param("limit") LocalDateTime limit,
      @Param("closed") MerchantStatus closed,
      @Param("prefix") String prefix);

  // 상태만 읽는다. 호출한 트랜잭션에 남은 이전 엔티티 값을 읽지 않기 위해 엔티티 대신 값만 조회한다
  @Query("select m.status from Merchant m where m.id = :id")
  Optional<MerchantStatus> findStatusById(@Param("id") Long id);

  // 가맹점 점주와 지갑 주인(이용자)이 같은 사람인지(전화번호가 같은지) 확인한다. 점주가 없는 가맹점은 false.
  // 탈퇴하면 전화번호가 빈 값이 되므로(#306) 빈 값끼리는 같은 사람으로 보지 않는다
  @Query(
      "select count(m) > 0 from Merchant m, User owner, Wallet w, User payer"
          + " where m.id = :merchantId and owner.id = m.ownerId"
          + " and w.id = :walletId and payer.id = w.userId"
          + " and owner.phone <> '' and owner.phone = payer.phone")
  boolean isOwnedBySamePerson(@Param("merchantId") Long merchantId, @Param("walletId") Long walletId);
}
