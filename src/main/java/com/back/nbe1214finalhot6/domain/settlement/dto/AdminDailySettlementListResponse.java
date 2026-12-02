package com.back.nbe1214finalhot6.domain.settlement.dto;

import com.back.nbe1214finalhot6.common.response.PageResponse;
import java.time.LocalDate;

public record AdminDailySettlementListResponse(
    LocalDate date,
    AdminDailySettlementSummary summary,
    PageResponse<AdminDailySettlementItem> items) {}
