package jabaclass.payment.domain.model;

/** 외부 PG 처리 상태. 주문의 재고/예치금 확정 진행 상태와 구분한다. */
public enum PaymentStatus {
	/** PG 승인을 시작할 수 있는 상태. */
	READY,
	/** 승인 작업을 선점한 상태. 만료 작업이 변경할 수 없다. */
	CONFIRMING,
	/** PG 응답 유실 등으로 결과 조회가 필요한 상태. 확정 실패가 아니다. */
	UNKNOWN,
	/** 결제 처리 완료. PG 0원이면 외부 거래 없는 내부 완료다. */
	PAID,
	/** 주문이 요청한 정책상 PG 취소 완료. PG 전액 반환을 뜻하지 않는다. */
	CANCELLED,
	/** PG에서 실패를 확인했다. */
	FAILED,
	/** 승인 시작이 차단된 미결제 상태. */
	EXPIRED
}
