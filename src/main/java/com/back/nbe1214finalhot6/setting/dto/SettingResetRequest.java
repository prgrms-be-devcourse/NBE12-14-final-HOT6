package com.back.nbe1214finalhot6.setting.dto;

import jakarta.validation.Valid;

/**
 * 기본값으로 되돌릴 때의 요청.
 *
 * @param notice 함께 등록할 공지. 공지를 쓰는 키는 필수이고, 대비금·긴급중단선처럼 공지를 쓰지 않는 키는 비운다
 */
public record SettingResetRequest(@Valid SettingNoticeRequest notice) {}
