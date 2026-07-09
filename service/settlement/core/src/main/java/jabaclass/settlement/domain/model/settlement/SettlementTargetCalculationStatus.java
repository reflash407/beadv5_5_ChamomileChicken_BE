package jabaclass.settlement.domain.model.settlement;

public enum SettlementTargetCalculationStatus {
	/** 원천 적재 완료, 계산 대기. */
	PENDING,
	/** 원결제 미수신/미계산 또는 판매자/정책/금액 불일치로 보류. 재실행 시 재검증한다. */
	ON_HOLD,
	/** 원천 오류가 확인되어 재실행에서 제외한다. */
	INVALID,
	/** 건별 수수료와 순정산액 확정. */
	CALCULATED
}
