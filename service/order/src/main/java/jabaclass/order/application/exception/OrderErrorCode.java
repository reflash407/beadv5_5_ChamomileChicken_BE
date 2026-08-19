package jabaclass.order.application.exception;

import org.springframework.http.HttpStatus;

import jabaclass.order.common.error.ErrorCode;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum OrderErrorCode implements ErrorCode {
	ORDER_REQUEST_INVALID(HttpStatus.BAD_REQUEST, "유효한 주문 요청과 requestKey가 필요합니다."),
	ORDER_REQUEST_KEY_REQUIRED(HttpStatus.BAD_REQUEST, "requestKey가 필요합니다."),
	ORDER_REQUEST_KEY_CONFLICT(HttpStatus.CONFLICT, "같은 주문 키에 다른 요청"),
	ORDER_EXPECTED_PG_AMOUNT_INVALID(HttpStatus.BAD_REQUEST, "확인한 PG 결제액을 원 단위로 입력해 주세요."),
	ORDER_CHECKOUT_AMOUNT_CHANGED(HttpStatus.CONFLICT, "결제 금액이 변경되었습니다. 금액을 다시 확인해 주세요."),
	ORDER_COUPON_UNSUPPORTED(HttpStatus.BAD_REQUEST, "현재 주문에서는 선택형 쿠폰을 사용할 수 없습니다."),
	ORDER_PAYMENT_METHOD_UNSUPPORTED(HttpStatus.BAD_REQUEST, "지원하지 않는 PG 결제 수단"),
	ORDER_CANCELLATION_NOT_FOUND(HttpStatus.NOT_FOUND, "주문 취소 정보를 찾을 수 없습니다."),
	ORDER_CANCELLATION_STATE_CONFLICT(HttpStatus.CONFLICT, "현재 주문 또는 취소 상태에서는 취소를 처리할 수 없습니다."),
	ORDER_REFUND_POLICY_CONFLICT(HttpStatus.CONFLICT, "기존 정책상 환불 불가"),
	ORDER_PAYMENT_EVENT_INVALID(HttpStatus.BAD_REQUEST, "결제 또는 환불 이벤트가 주문 정보와 일치하지 않습니다."),
	ORDER_PAYMENT_STATE_CONFLICT(HttpStatus.CONFLICT, "현재 주문 상태에서는 결제를 완료할 수 없습니다."),
	ORDER_PRICE_SNAPSHOT_INVALID(HttpStatus.BAD_GATEWAY, "가격 스냅샷 등식 불일치"),
	ORDER_RESERVATION_SNAPSHOT_INVALID(HttpStatus.BAD_GATEWAY, "예약 스냅샷 불일치"),
	ORDER_DEPOSIT_RESPONSE_INVALID(HttpStatus.BAD_GATEWAY, "예치금 작업 응답 불일치"),
	ORDER_DEPOSIT_HOLD_NOT_CONFIRMED(HttpStatus.BAD_GATEWAY, "보류 확인 실패"),
	ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."),
	ORDER_ACCESS_DENIED(HttpStatus.FORBIDDEN, "본인의 주문만 조회 및 취소할 수 있습니다."),
	ORDER_CANCEL_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "현재 주문 상태에서는 취소할 수 없습니다."),
	ORDER_DEPOSIT_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "사용 가능한 예치금이 부족합니다."),
	ORDER_PRODUCT_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "예약 가능한 상품 일정이 아닙니다."),
	ORDER_QUANTITY_INVALID(HttpStatus.BAD_REQUEST, "수량은 1 이상이어야 합니다."),
	ORDER_PRODUCT_USER_ID_REQUIRED(HttpStatus.BAD_REQUEST, "상품 소유자 ID는 비어 있을 수 없습니다."),
	ORDER_PRICE_INVALID(HttpStatus.BAD_REQUEST, "주문 가격은 0 이상이어야 합니다."),
	ORDER_DEPOSIT_AMOUNT_INVALID(HttpStatus.BAD_REQUEST, "예치금 사용 금액은 0 이상이어야 합니다."),
	ORDER_DEPOSIT_AMOUNT_EXCEEDS_PRICE(HttpStatus.BAD_REQUEST, "예치금 사용 금액은 주문 가격보다 클 수 없습니다."),
	ORDER_PRODUCT_PRICE_INVALID(HttpStatus.BAD_REQUEST, "상품 가격은 0 이상이어야 합니다."),
	ORDER_PAYMENT_MISMATCH(HttpStatus.BAD_REQUEST, "주문에 연결된 결제 정보가 일치하지 않습니다."),
	ORDER_EXPIRE_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "PENDING 상태만 만료 가능합니다."),
	ORDER_PAY_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "PENDING 상태만 결제 완료 처리할 수 있습니다."),
	ORDER_FAIL_PAYMENT_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "PENDING 상태만 결제 실패 처리할 수 있습니다."),
	ORDER_REFUND_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "PAID 상태만 환불할 수 있습니다."),
	ORDER_REFUND_POLICY_EXPIRED(HttpStatus.BAD_REQUEST, "환불 가능 기간이 지났습니다."),
	EXTERNAL_PAYMENT_ERROR(HttpStatus.BAD_GATEWAY, "결제 서비스 응답 오류가 발생했습니다."),
	EXTERNAL_PRODUCT_ERROR(HttpStatus.BAD_GATEWAY, "상품 서비스 응답 오류가 발생했습니다."),
	EXTERNAL_DEPOSIT_ERROR(HttpStatus.BAD_GATEWAY, "예치금 서비스 응답 오류가 발생했습니다.");

	private final HttpStatus status;
	private final String message;

	@Override
	public HttpStatus getStatus() {
		return status;
	}

	@Override
	public String getMessage() {
		return message;
	}
}
