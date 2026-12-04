package com.back.nbe1214finalhot6.setting.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * 설정 값 변경 요청.
 *
 * @param value 새 값. 키의 최솟값 이상, 하드 상한 이하여야 한다
 * @param notice 함께 등록할 공지. 한도 변경은 항상 알리므로 공지를 쓰는 키는 필수이고, 대비금·긴급중단선처럼 공지를 쓰지 않는 키는 비운다
 */
public record SettingUpdateRequest(@NotNull Long value, @Valid SettingNoticeRequest notice) {}
