# 환불 요청

1. 고객이 `DELETE /api/v1/orders/{orderId}/refund`를 호출한다.
2. Order는 소유자, 주문 상태, 클래스 시작일과 정책을 확인하고 취소 작업을 `PROCESSING`으로 저장한다. 같은 주문에 기존 작업이 있으면 기존 기록을 사용한다.
3. Order는 주문 ID, 결제 ID, 취소 ID와 PG 환불액을 `POST /api/v1/payments/internal/refunds`로 전달한다.
4. Payment는 취소 ID 기준으로 기존 작업을 확인한다. PG 반환액이 양수면 같은 취소 ID를 요청 키로 사용하고, 0원이면 내부 취소 처리를 완료한다.

외부 호출과 응답 확인은 취소 작업 저장 후 진행한다. 고객의 요청은 `202 Accepted`로 접수하고 `GET /api/v1/orders/{orderId}/refund-info`에서 진행 상태를 확인한다.
