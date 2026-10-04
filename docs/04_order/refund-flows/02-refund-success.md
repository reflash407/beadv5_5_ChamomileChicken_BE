# 환불 완료와 원천 이벤트

Payment는 PG 원거래에서 취소 결과를 확인해 해당 취소를 `COMPLETED`로 반영하고 `PAYMENT_REFUND_COMPLETED`를 발행한다. Order는 이벤트의 결제 ID, 취소 ID와 금액이 저장된 주문 환불 작업과 일치하는지 확인한다.

확인되면 Order는 환불 작업을 `COMPLETED`로 변경하고 `ORDER_STOCK_REFUND_REQUESTED`, 필요한 경우 `ORDER_DEPOSIT_RETURN_REQUESTED`, 그리고 `SETTLEMENT_REFUND_COMPLETED`를 같은 트랜잭션에 기록한다. 원결제 결과인 주문의 `PAID`는 유지한다.

Product는 기존 주문 예약을 환불 상태로 전환한다. User는 해당 주문에 사용했던 예치금의 정책상 반환액을 처리한다. 정산은 환불 완료 이벤트로 원결제와 연결할 환불 대상을 적재한다.
