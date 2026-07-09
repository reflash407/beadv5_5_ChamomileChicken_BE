package jabaclass.settlement.application.exception;

import jabaclass.settlement.common.error.BusinessException;

/** 다음 실행에서 다시 검증할 계산 업무 오류다. */
public class SettlementCalculationHoldException extends BusinessException {

	public SettlementCalculationHoldException(SettlementCalculationErrorCode errorCode) {
		super(errorCode);
	}

	public SettlementCalculationHoldException(SettlementCalculationErrorCode errorCode, String detail) {
		super(errorCode, detail);
	}
}
