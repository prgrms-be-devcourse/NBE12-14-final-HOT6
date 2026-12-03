package com.back.nbe1214finalhot6.domain.payment.controller;

import com.back.nbe1214finalhot6.common.idempotency.IdempotencyKeys;
import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.common.security.OwnedResources;
import com.back.nbe1214finalhot6.domain.auth.security.AuthUser;
import com.back.nbe1214finalhot6.domain.auth.service.PinService;
import com.back.nbe1214finalhot6.domain.payment.dto.PayRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Tag(name = "결제", description = "QR 결제 승인, 검증, 조회 및 취소 관련 API")
@Slf4j
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

  private final PaymentFacade paymentFacade;
  private final PaymentQueryService paymentQueryService;
  private final PaymentCancelService paymentCancelService;
  private final OwnedResources ownedResources; //인증인가
  private final PinService pinService;

  @Operation(
      summary = "QR 결제",
      description =
          "멱등키 헤더로 중복 결제를 방지하며 QR 결제를 요청한다. 결제를 시작하기 전에 PIN(숫자 6자리)을 검증하고, "
              + "틀리면 400(AUTH-005, 남은 횟수), 5회 틀려 잠겼으면 409(AUTH-006)이며 이때는 결제 기록도 QR 사용 처리도 일어나지 않는다. "
              + "같은 멱등키로 결제를 다시 보내면 PIN 도 다시 보내야 한다(재조회 API 는 PIN 이 필요 없다). "
              + "다른 요청이 지갑 등의 락을 오래 쥐어 2초 넘게 기다리면 503(PAY-005), 처리가 3초를 넘으면 408(PAY-004)이다. "
              + "둘 다 돈은 움직이지 않고 FAILED 로 기록되며, 같은 멱등키로는 같은 실패가 돌아오므로 다시 결제하려면 새 멱등키로 요청한다")
  @PostMapping
  public ApiResponse<PaymentResponse> pay(
          @RequestHeader("Idempotency-Key") String keyHeader,
          @RequestBody @Valid PayRequest request,
          @AuthenticationPrincipal AuthUser user) {
    String key = IdempotencyKeys.validate(keyHeader);
    // PIN 이 틀리면 여기서 끝난다. 결제 기록도, QR 사용 처리도 일어나지 않는다
    pinService.verify(user.userId(), request.pin());
    Long walletId = ownedResources.walletIdOf(user);
    PaymentRequest trusted =
            new PaymentRequest(walletId, request.qrToken(), request.cashbackUsed());
    return ApiResponse.ok(paymentFacade.pay(key, trusted));
  }
  @Operation(
      summary = "응답 못 받은 QR 결제 재조회",
      description =
          "응답을 못 받은 결제를 같은 멱등키로 다시 조회한다. "
              + "결제를 새로 처리하지 않고 저장된 결과만 반환한다. "
              + "상태는 COMPLETED(완료) / FAILED(failureCode 참고) / PROCESSING(처리 중, 잠시 후 다시 조회) / CANCELED. "
              + "60초 넘게 PROCESSING 으로 멈춘 결제는 서버가 FAILED(PAY-004)로 정리하며, 이때도 돈은 움직이지 않았다. "
              + "404(PAY-003)는 서버가 받은 적 없는 키라는 뜻이므로 같은 키로 다시 결제해도 된다")
  @GetMapping("/by-key/{key}")
  public ApiResponse<PaymentResponse> requery(
      @PathVariable String key,
      @AuthenticationPrincipal AuthUser user) {
    String validKey = IdempotencyKeys.validate(key);
    Long walletId = ownedResources.walletIdOf(user);
    return ApiResponse.ok(paymentQueryService.findByKey(walletId, validKey));
  }

  @Operation(summary = "결제 취소",
             description = "가맹점주가 결제 완료된 결제 1건을 전액 취소한다. 이미 취소된 결제는 기존 결과를 그대로 반환한다. "
                 + "COMPLETED 가 아닌 결제는 409(PAY-006), 다른 가맹점의 결제는 403(PAY-007). "
                 + "다른 요청이 락을 오래 쥐어 2초 넘게 기다리면 503(PAY-005), 처리가 3초를 넘으면 408(PAY-004)이며 "
                 + "둘 다 아무것도 바뀌지 않으므로(환급·적립 취소 없음) 같은 요청을 그대로 다시 보내면 된다")
  @PostMapping("/{id}/cancel")
  public ApiResponse<PaymentResponse> cancel(
      @PathVariable Long id,
      @AuthenticationPrincipal AuthUser user) {
    Long merchantId = ownedResources.merchantIdOf(user);
    return ApiResponse.ok(paymentCancelService.cancel(merchantId, id));
  }
}
