package com.back.nbe1214finalhot6.domain.cashback.repository;

import java.math.BigDecimal;

/** 적용 요율별 금액 합계. */
public interface RateAmount {

  BigDecimal getRate();

  long getAmount();
}
