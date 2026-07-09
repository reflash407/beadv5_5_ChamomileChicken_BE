package jabaclass.settlement.application.exception;

import org.springframework.http.HttpStatus;

import jabaclass.settlement.common.error.ErrorCode;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum SettlementBatchErrorCode implements ErrorCode {

	SETTLEMENT_PREPARATION_MISSING(HttpStatus.INTERNAL_SERVER_ERROR, "계산에 필요한 월 정산 행이 없습니다."),
	SETTLEMENT_CALCULATION_MISMATCH(HttpStatus.INTERNAL_SERVER_ERROR, "기존 정산 계산과 원천이 일치하지 않습니다."),
	ORIGINAL_PAYMENT_CALCULATION_DUPLICATE(HttpStatus.INTERNAL_SERVER_ERROR, "한 결제에 매출 계산 결과가 여러 개입니다."),
	TRANSFER_CONFIGURATION_INVALID(HttpStatus.INTERNAL_SERVER_ERROR, "송금 실행 설정이 올바르지 않습니다."),
	TRANSFER_RETRY_INTERRUPTED(HttpStatus.INTERNAL_SERVER_ERROR, "송금 재시도 대기가 중단됐습니다."),
	SETTLEMENT_BATCH_ALREADY_RUNNING(HttpStatus.CONFLICT, "이미 실행 중인 정산 배치입니다."),
	SETTLEMENT_CALCULATION_CHANGE_REJECTED(HttpStatus.CONFLICT, "현재 정산 상태에서는 계산 변경을 진행할 수 없습니다."),
	SETTLEMENT_CALCULATE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "정산 계산 배치 실행에 실패했습니다."),
	SETTLEMENT_AGGREGATE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "정산 집계 배치 실행에 실패했습니다."),
	SETTLEMENT_TRANSFER_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "정산 송금 배치 실행에 실패했습니다."),
	SETTLEMENT_BATCH_PARAMETER_INVALID(HttpStatus.BAD_REQUEST, "배치 실행 파라미터가 올바르지 않습니다.");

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
