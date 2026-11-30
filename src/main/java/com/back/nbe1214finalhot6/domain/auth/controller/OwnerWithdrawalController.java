package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.OwnerWithdrawalRequest;
import com.back.nbe1214finalhot6.domain.auth.security.AuthUser;
import com.back.nbe1214finalhot6.domain.auth.service.OwnerWithdrawalService;
import com.back.nbe1214finalhot6.domain.auth.service.PinService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 점주 탈퇴 API. 누가 탈퇴하는지는 요청이 아니라 토큰으로 정한다. */
@Tag(name = "탈퇴", description = "회원 탈퇴 미리보기와 실행 API")
@RestController
@RequestMapping("/api/owners/withdraw")
@RequiredArgsConstructor
public class OwnerWithdrawalController {

  private final PinService pinService;
  private final OwnerWithdrawalService ownerWithdrawalService;

  @Operation(
      summary = "점주 탈퇴",
      description =
          "가맹점이 없거나 해지 완료인 점주를 탈퇴 처리한다. 간편 비밀번호(숫자 6자리)가 필요하다. "
              + "PIN 이 틀리면 400(AUTH-005, 남은 횟수), 5회 틀려 잠겼으면 409(AUTH-006), "
              + "가맹점이 영업 중이거나 해지 진행 중이면 409(AUTH-010)이며 이때는 아무것도 바뀌지 않는다. "
              + "이미 탈퇴했으면 401(AUTH-004). 모의계좌의 잔액·거래 기록과 가맹점·결제·정산 기록은 보관한다")
  @PostMapping
  public ApiResponse<Void> withdraw(
      @RequestBody @Valid OwnerWithdrawalRequest request,
      @AuthenticationPrincipal AuthUser user) {
    // PIN 은 탈퇴 트랜잭션 밖에서 확인해야 실패 횟수가 남는다
    pinService.verify(user.userId(), request.pin());
    ownerWithdrawalService.withdraw(user.userId());
    return ApiResponse.ok(null);
  }
}
