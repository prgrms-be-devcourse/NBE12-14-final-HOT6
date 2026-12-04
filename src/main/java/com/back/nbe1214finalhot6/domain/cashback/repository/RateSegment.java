package com.back.nbe1214finalhot6.domain.cashback.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 요율 구간의 값. 엔티티를 읽어 두지 않으려고 조회에서 바로 만든다. {@code endsAt} 이 null 이면 무기한이다. */
public record RateSegment(BigDecimal rate, LocalDateTime startsAt, LocalDateTime endsAt) {}
