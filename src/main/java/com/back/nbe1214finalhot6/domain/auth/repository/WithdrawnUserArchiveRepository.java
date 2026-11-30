package com.back.nbe1214finalhot6.domain.auth.repository;

import com.back.nbe1214finalhot6.domain.auth.entity.WithdrawnUserArchive;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WithdrawnUserArchiveRepository extends JpaRepository<WithdrawnUserArchive, Long> {

  /** 보관 기한이 지난(같은 시각 포함) 행을 지운다. 지운 행 수를 돌려준다. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query("delete from WithdrawnUserArchive a where a.expiresAt <= :now")
  int deleteExpired(@Param("now") LocalDateTime now);
}
