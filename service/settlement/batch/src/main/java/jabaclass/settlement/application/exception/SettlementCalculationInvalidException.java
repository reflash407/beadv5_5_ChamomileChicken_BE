package jabaclass.settlement.application.exception;

import jabaclass.settlement.common.error.BusinessException;

/** 계산을 다시 실행해도 해결되지 않는 원천 오류다. */
public class SettlementCalculationInvalidException extends BusinessException {

	public SettlementCalculationInvalidException(SettlementCalculationErrorCode errorCode) {
		super(errorCode);
	}
}
