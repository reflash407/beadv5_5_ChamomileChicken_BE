package jabaclass.settlement.application.exception;

import org.springframework.http.HttpStatus;

import jabaclass.settlement.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SettlementCalculationErrorCode implements ErrorCode {

	SELLER_PROFILE_MISSING(HttpStatus.CONFLICT, "판매자 승인 프로필 대기"),
	PAYMENT_BEFORE_SELLER_APPROVAL(HttpStatus.BAD_REQUEST, "판매자 승인시각 이전 매출: 원천 보정 필요"),
	MONTHLY_GRADE_MISSING(HttpStatus.CONFLICT, "판매자 월별 등급 누락"),
	GRADE_POLICY_MISSING(HttpStatus.INTERNAL_SERVER_ERROR, "등급 정책 이력 누락"),
	PROMOTION_ASSIGNMENT_MISSING(HttpStatus.CONFLICT, "신규 판매자 우대 이력 대기"),
	PROMOTION_POLICY_MISSING(HttpStatus.INTERNAL_SERVER_ERROR, "우대 정책 이력 누락"),
	BASE_FEE_RATE_INVALID(HttpStatus.INTERNAL_SERVER_ERROR, "기본 수수료율 범위 오류"),
	APPLIED_FEE_RATE_INVALID(HttpStatus.INTERNAL_SERVER_ERROR, "수수료율 범위 오류"),
	PAYMENT_AMOUNT_OR_QUANTITY_INVALID(HttpStatus.BAD_REQUEST, "매출 금액/수량 오류"),
	REFUND_TRACKING_ID_MISSING(HttpStatus.BAD_REQUEST, "환불 추적 ID 누락: 결제 ID, 환불 ID, 주문 취소 ID 필수"),
	ORIGINAL_PAYMENT_MISSING(HttpStatus.CONFLICT, "원매출 계산 대기"),
	REFUND_BEFORE_PAYMENT(HttpStatus.BAD_REQUEST, "환불 발생 시각이 원결제 발생 시각보다 이릅니다."),
	REFUND_ORIGINAL_MISMATCH(HttpStatus.BAD_REQUEST, "환불 원매출 금액/식별자/수량 불일치");

	private final HttpStatus status;
	private final String message;
}
