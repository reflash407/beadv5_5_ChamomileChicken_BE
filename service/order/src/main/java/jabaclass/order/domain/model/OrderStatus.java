package jabaclass.order.domain.model;

/** 주문의 원결제 결과. 환불은 OrderRefund에서 관리한다. */
public enum OrderStatus {
	/** 주문을 선저장했으며 대금 처리가 완료되지 않았다. */
	PENDING,
	/** 원결제 성공을 확인했다. */
	PAID,
	/** 주문 준비 또는 결제가 확정 실패했다. 확보한 자원은 별도 이벤트로 해제한다. */
	FAILED,
	/** 미결제 만료를 확인했다. 확보한 자원은 별도 이벤트로 해제한다. */
	EXPIRED
}
