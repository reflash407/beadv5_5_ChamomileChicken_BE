# 결제 승인과 자원 확정

1. 클라이언트는 `POST /api/v1/payments/confirm`에 주문 ID, `paymentKey`와 PG 금액을 보낸다.
2. Payment는 저장된 금액을 확인하고 Order를 통해 주문, 결제 ID, 고객, 금액을 대조한다.
3. 승인 키와 `CONFIRMING`을 기록하고 PG를 호출한다. 이어서 PG 원거래 조회에서 결제 키, 주문 ID, PG 금액을 검증하고 `DONE`을 확인하면 `PAID`로 전환한다.
4. Payment는 결제 상태 이력과 `PAYMENT_COMPLETED` Outbox를 저장한다. Order는 같은 결제를 이미 반영했다면 현재 상태를 유지한다.
5. Order를 `PAID`로 확정하는 트랜잭션에서 `ORDER_STOCK_CONFIRM_REQUESTED`, 필요한 경우 `ORDER_DEPOSIT_CAPTURE_REQUESTED` 및 `SETTLEMENT_PAYMENT_COMPLETED`를 Outbox에 저장한다.

좌석 예약의 확정은 Product가, 보류 예치금의 사용 확정은 User가 각각 처리한다. 전액 예치금 결제는 PG를 호출하지 않고 내부 결제 결과를 확정한다.
