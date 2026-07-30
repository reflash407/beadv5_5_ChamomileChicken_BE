package jabaclass.payment.domain.model;

/** PG 취소 작업 상태이며 고객 예치금 반환/재고 복구 상태를 포함하지 않는다. */
public enum PaymentCancellationStatus {
	/** 취소 작업을 먼저 저장한 상태. */
	PENDING,
	/** PG 요청 결과 불명. 같은 멱등키로 확인/재시도한다. */
	UNKNOWN,
	/** PG 취소 확인 또는 PG 0원 내부 처리 완료. */
	COMPLETED,
	/** PG에서 확정 거절된 상태. */
	FAILED
}
