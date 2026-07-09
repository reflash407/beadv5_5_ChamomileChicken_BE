package jabaclass.settlement.common.error;

import org.springframework.http.HttpStatus;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum SettlementErrorCode implements ErrorCode {

	SETTLEMENT_EVENT_INVALID(HttpStatus.BAD_REQUEST, "정산 이벤트 형식이 올바르지 않습니다."),
	INVALID_SETTLEMENT_TARGET(HttpStatus.BAD_REQUEST, "정산 원천이 올바르지 않습니다."),
	REFUND_TRACKING_ID_MISSING(HttpStatus.BAD_REQUEST, "환불 이벤트에 결제 ID, 환불 ID, 주문 취소 ID가 필요합니다."),
	SETTLEMENT_SOURCE_CONFLICT(HttpStatus.CONFLICT, "같은 정산 업무 키의 내용이 다릅니다."),
	SELLER_APPROVAL_CONFLICT(HttpStatus.CONFLICT, "판매자 승인시각이 기존 기록과 일치하지 않습니다."),
	INVALID_SELLER_PROFILE(HttpStatus.BAD_REQUEST, "판매자 승인 정보가 올바르지 않습니다."),
	INVALID_SELLER_GRADE(HttpStatus.BAD_REQUEST, "판매자 등급이 올바르지 않습니다."),
	INVALID_SELLER_GRADE_POLICY(HttpStatus.BAD_REQUEST, "판매자 등급 정책이 올바르지 않습니다."),
	INVALID_SETTLEMENT_PROMOTION(HttpStatus.BAD_REQUEST, "정산 우대 정보가 올바르지 않습니다."),
	INVALID_SETTLEMENT(HttpStatus.BAD_REQUEST, "월간 정산 정보가 올바르지 않습니다."),
	SETTLEMENT_AGGREGATION_MISMATCH(HttpStatus.INTERNAL_SERVER_ERROR, "정산 계산 스냅샷과 집계 결과가 일치하지 않습니다."),
	SETTLEMENT_TRANSFER_RETRY_NOT_ALLOWED(HttpStatus.CONFLICT, "확정 실패만 재송금 대상으로 등록할 수 있습니다."),
	SETTLEMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "정산 정보를 찾을 수 없습니다."),
	SETTLEMENT_PROMOTION_NOT_FOUND(HttpStatus.INTERNAL_SERVER_ERROR, "정산 프로모션 정보를 찾을 수 없습니다."),
	SELLER_GRADE_POLICY_NOT_FOUND(HttpStatus.INTERNAL_SERVER_ERROR, "판매자 등급 정책을 찾을 수 없습니다."),
	INVALID_SETTLEMENT_STATUS(HttpStatus.BAD_REQUEST, "정산 상태가 올바르지 않습니다."),
	INVALID_SETTLEMENT_AMOUNT(HttpStatus.BAD_REQUEST, "정산 금액이 올바르지 않습니다."),
	SETTLEMENT_TRANSFER_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "송금이 불가능한 정산입니다."),
	SETTLEMENT_ACCOUNT_NOT_FOUND(HttpStatus.BAD_REQUEST, "판매자 정산 계좌 정보가 없습니다."),
	SETTLEMENT_ACCOUNT_NOT_ACTIVE(HttpStatus.BAD_REQUEST, "판매자 정산 계좌가 비활성 상태입니다.");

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
