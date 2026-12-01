package com.back.nbe1214finalhot6.domain.settlement.dto;

import com.back.nbe1214finalhot6.common.response.PageResponse;
import java.time.YearMonth;

public record AdminMonthlySettlementListResponse(
    YearMonth month,
    AdminMonthlySettlementSummary summary,
    PageResponse<AdminMonthlySettlementItem> items) {}
