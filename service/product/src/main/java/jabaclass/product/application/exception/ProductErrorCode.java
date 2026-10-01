package jabaclass.product.application.exception;

import org.springframework.http.HttpStatus;

import jabaclass.product.common.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ProductErrorCode implements ErrorCode {

	QUANTITY_INVALID(HttpStatus.BAD_REQUEST, "수량은 양수여야 합니다."),
	SELLER_DISCOUNT_DUPLICATE(HttpStatus.CONFLICT, "판매자 할인 중복"),
	PLATFORM_DISCOUNT_DUPLICATE(HttpStatus.CONFLICT, "플랫폼 할인 중복"),
	DISCOUNT_EXCEEDS_PRICE(HttpStatus.CONFLICT, "할인이 원가를 초과합니다."),
	DISCOUNT_PERIOD_CONFLICT(HttpStatus.CONFLICT, "같은 부담 주체의 할인 적용 기간이 겹칩니다."),
	DISCOUNT_POLICY_NOT_FOUND(HttpStatus.NOT_FOUND, "상품 할인 정책을 찾을 수 없습니다."),
	DISCOUNT_POLICY_INVALID(HttpStatus.BAD_REQUEST, "유효한 상품 할인 정책이 필요합니다."),
	STOCK_REQUEST_INVALID(HttpStatus.BAD_REQUEST, "예약 요청이 올바르지 않습니다."),
	STOCK_RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "재고 예약을 찾을 수 없습니다."),
	STOCK_RESERVATION_MISMATCH(HttpStatus.BAD_REQUEST, "동일 주문의 예약 내용이 다릅니다."),
	STOCK_RESERVATION_CLOSED(HttpStatus.CONFLICT, "취소된 예약은 다시 확보할 수 없습니다."),
	STOCK_DEADLINE_PASSED(HttpStatus.CONFLICT, "결제 마감 이후 예약"),
	STOCK_SCHEDULE_UNAVAILABLE(HttpStatus.CONFLICT, "판매할 수 없는 일정입니다."),
	STOCK_INSUFFICIENT(HttpStatus.CONFLICT, "재고가 부족합니다."),
	STOCK_CONFIRM_NOT_ALLOWED(HttpStatus.CONFLICT, "해제된 예약은 확정할 수 없습니다."),
	STOCK_RELEASE_NOT_ALLOWED(HttpStatus.CONFLICT, "확정 예약은 환불 작업으로 복원해야 합니다."),
	STOCK_REFUND_NOT_ALLOWED(HttpStatus.CONFLICT, "확보한 예약만 환불할 수 있습니다."),
	ORDER_EVENT_INVALID(HttpStatus.BAD_REQUEST, "주문 이벤트 형식이 올바르지 않습니다."),
	STOCK_EVENT_INVALID(HttpStatus.BAD_REQUEST, "재고 이벤트 식별자 또는 유형이 올바르지 않습니다.");

	private final HttpStatus status;
	private final String message;
}
