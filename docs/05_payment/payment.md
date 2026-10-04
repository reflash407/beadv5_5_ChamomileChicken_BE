# 결제 서비스

Payment는 상품 결제의 준비, PG 승인, 취소와 결과 확인을 담당한다. 주문 상태와 좌석·예치금 처리는 Order, Product, User에서 각각 관리한다.

## 저장되는 상태

| 테이블 | 상태와 역할 |
| --- | --- |
| `payments` | 주문별 결제. `READY`, `CONFIRMING`, `UNKNOWN`, `PAID`, `FAILED`, `EXPIRED`, `CANCELLED` |
| `payment_cancellations` | 주문 취소 ID 기준의 PG 취소 처리 이력. `PENDING`, `UNKNOWN`, `COMPLETED`, `FAILED` |
| `payment_status_history` | 결제 또는 취소 상태 전이의 이전·이후 상태와 사유 |
| `deposit_payments` | 예치금 충전용 PG 결제 |

`CANCELLED`는 주문이 요청한 정책상 PG 취소가 확인된 상태다. 부분 취소도 해당할 수 있다.

## 승인 흐름

- Order가 내부 준비 API를 호출하면 주문 ID로 결제를 조회하거나 생성한다. PG 금액이 0원이면 PG 승인 없이 내부 결제를 완료한다.
- 승인 요청의 PG 금액을 확인하고, Order에 주문과 결제 ID, 고객 ID, 금액을 검증한다.
- PG 호출 전 `CONFIRMING`과 `paymentKey`를 저장한다. 결과가 불명확하면 `UNKNOWN`으로 남기고 원거래 조회로 확인한다.
- 결제 웹훅과 복구 스케줄러는 저장된 `paymentKey`로 PG를 조회한다. 응답의 주문 ID, 결제 키와 금액이 일치해야 상태를 확정한다.
- 결제 기한이 지난 `READY` 건은 만료할 수 있다. 승인 중이거나 결과 미확정인 건은 원거래 조회 대상이다.

## 취소 흐름

Order의 취소 ID와 정책 금액을 기준으로 취소 작업을 저장한다. 원결제에서 기존 취소 결과를 확인하고 보낼 필요가 생기면 같은 취소 키를 사용한다. 확인된 결과는 결제 및 취소 이력에 반영하고 `PAYMENT_REFUND_COMPLETED`를 Outbox에 저장한다. Order는 이 이벤트를 받아 환불 후속 작업을 진행한다.

## 관련 문서

- [결제 API 명세](../00_api-spec/05-payment.md)
- [주문과 결제 복구](../04_order/payment-flows/payment-reliability.md)
- [환불 정책과 후속 처리](../04_order/refund-flows/00-overview.md)
