# 05. 결제 API

## 상품 결제

| 메서드와 경로 | 역할 |
| --- | --- |
| POST `/api/v1/payments/confirm` | 고객 JWT로 PG 승인 요청 |
| POST `/api/v1/payments/webhooks` | 외부 결제 웹훅을 받아 내부에 저장된 결제 키로 PG 원거래 조회 |

`/confirm` 본문은 `orderId`, `paymentKey`, 정수 원 단위의 `amount`를 받는다. 성공 응답의 `data`에는 `paymentId`, `orderId`, `pgAmount`, `status`, `paidAt`가 포함된다. 잠시 결과를 확정할 수 없으면 `PAYMENT_CONFIRM_PENDING`에 해당하는 오류를 반환한다.

## 주문 서비스 내부 호출

| 메서드와 경로 | 역할 |
| --- | --- |
| POST `/api/v1/payments/internal/prepare` | `orderId`, `pgAmount`, `paymentMethod`, `paymentDeadline`으로 결제 준비 |
| GET `/api/v1/payments/internal/orders/{orderId}` | 주문 ID로 기존 결제 상태 조회 |
| POST `/api/v1/payments/internal/expire` | 결제 기한이 지난 주문의 결제를 확인하고 가능한 경우 만료 |
| POST `/api/v1/payments/internal/refunds` | 주문 취소 ID를 사용하는 PG 취소 처리 |

## 예치금 충전

| 메서드와 경로 | 역할 |
| --- | --- |
| POST `/api/v1/payments/deposits/prepare` | 예치금 충전 결제 준비. `userId`, `paymentMethod`, `amount` |
| POST `/api/v1/payments/deposits/confirm` | 예치금 충전 결제 승인. `paymentId`, `paymentKey`, `amount` |

결제 승인과 취소 상태의 의미는 [결제 서비스](../05_payment/payment.md)를 참고한다.
