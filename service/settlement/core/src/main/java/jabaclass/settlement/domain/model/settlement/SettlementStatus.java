package jabaclass.settlement.domain.model.settlement;

public enum SettlementStatus {
	/** 월 정산 ID를 발급했고 합계는 아직 확정하지 않았다. */ PREPARING,
	/** 계산/합산 완료. 양수 금액만 송금을 요청한다. */ CREATED,
	/** 요청과 시도 기록을 커밋했고 송금 요청/처리 중이다. */ PENDING,
	/** 이전에 저장된 결과 불명 상태. 새 요청은 확인 중에도 PENDING을 유지한다. */ UNKNOWN,
	/** 자동 처리만으로 확정할 수 없어 관리자의 확인이 필요하다. */ NEEDS_REVIEW,
	/** 송금사의 확정 성공을 반영했다. */ COMPLETED,
	/** 요청 사전 검증 또는 송금사의 명확한 최종 실패. */ FAILED;

	public boolean isTerminal() {
		return this == COMPLETED || this == FAILED;
	}
}
