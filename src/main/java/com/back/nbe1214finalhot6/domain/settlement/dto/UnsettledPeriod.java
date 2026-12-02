package com.back.nbe1214finalhot6.domain.settlement.dto;

import java.time.LocalDate;

/** 일 정산이 시작되기 전이라 일 정산에 들어가지 않은 구간. 양 끝 날짜를 포함한다. */
public record UnsettledPeriod(LocalDate from, LocalDate to) {}
