# 04. Order Service (9005)

> 인증 범례 및 공통 응답 형식 → [API_SPEC.md](00-API_SPEC.md)

---

## 주문 (Order)

| Method | Path | Auth | 설명 |
|--------|------|------|------|
| POST | `/api/v1/orders/quote` | ✅ JWT | 할인과 예치금을 반영한 결제 예정액 계산 |
| POST | `/api/v1/orders` | ✅ JWT | 주문 생성 |
| GET | `/api/v1/orders` | ✅ JWT | 내 주문 목록 |
| GET | `/api/v1/orders/{orderId}` | ✅ JWT | 주문 상세 조회 |
| DELETE | `/api/v1/orders/{orderId}/refund` | ✅ JWT | 주문 환불 요청 |
| GET | `/api/v1/orders/{orderId}/refund-info` | ✅ JWT | 주문 환불 정보 조회 |

---

### 결제 화면 조회

프론트는 Product와 User의 조회 API를 게이트웨이를 통해 호출한다.

| 서비스 | API | 화면에 사용할 값 |
|---|---|---|
| Product | `GET /api/v1/products/schedules/{scheduleId}/checkout?quantity=2` | 일정, 남은 좌석, 단가, 적용된 상품 할인, 할인 후 금액 |
| User | `GET /api/v1/deposits/me` | 로그인한 고객의 예치금 잔액 `balance` |

화면에 처음 표시할 상품·잔액 정보는 별도로 조회한다. 고객이 예치금 사용액을 선택하면 Order가 견적을 계산하고 프론트는 응답의 `pgAmount`를 표시한다. 지원하는 PG 결제 수단은 `TOSS`다.

### POST `/api/v1/orders/quote`

`productId`, `productScheduleId`, `quantity`, `depositAmount`를 보낸다. 선택형 쿠폰을 위한 `couponId`는 현재 생략하거나 null로 보낸다. Order는 Product가 계산한 상품 할인과 User의 현재 잔액을 확인한다. 응답에는 단가, 원가, 할인액, 예치금 사용 한도, 선택한 예치금, `totalAmount`와 `pgAmount`가 포함된다. 이 호출은 주문을 생성하거나 좌석·예치금을 확보하지 않는다.

표시한 `pgAmount`를 최종 요청의 `expectedPgAmount`로 사용한다. 예치금 사용 한도를 초과하면 사용액을 조정해 견적을 다시 요청한다.

### POST `/api/v1/orders`

고객이 화면의 결제액을 확인하고 최종 버튼을 누르면 호출한다. Order는 최신 상품 견적으로 금액을 다시 계산하고 주문에 커밋한 뒤, 좌석·예치금 확보와 결제 준비를 진행한다. 동일 주문을 재개하면 저장한 주문 금액을 사용한다. 결제 ID가 연결되기 전에는 같은 주문 ID로 좌석 예약과 예치금 보류를 요청하고 각 서비스가 기존 확보 여부를 확인한다.

**Request Body**
```json
{
  "productId": "uuid",
  "productScheduleId": "uuid",
  "quantity": 2,
  "productPrice": 30000,
  "depositAmount": 10000,
  "expectedPgAmount": 45000,
  "paymentMethod": "TOSS",
  "requestKey": "같은 요청을 다시 보낼 때 유지하는 키"
}
```

`expectedPgAmount`는 고객이 확인한 원 단위 금액이다. 서버는 상품에서 확정한 금액으로 PG 결제액을 계산하고 두 값이 일치할 때만 결제 준비를 진행한다. 같은 요청의 재시도에는 `requestKey`를 유지하고, 금액이나 선택 조건을 바꿔 다시 주문할 때는 새 키를 사용한다.

**Response** `201 Created`
```json
{
  "id": "uuid",
  "buyerId": "uuid",
  "productId": "uuid",
  "productScheduleId": "uuid",
  "quantity": 2,
  "totalAmount": 55000,
  "depositAmount": 10000,
  "pgAmount": 45000,
  "paymentId": "uuid",
  "paymentStatus": "READY",
  "status": "PENDING",
  "nextAction": "PG_REQUIRED"
}
```

`nextAction`이 `PG_REQUIRED`일 때 결제창을 연다. `WAIT_FOR_ORDER`면 같은 주문을 조회한다.

상품·잔액 부족이나 금액 변경이 확정되면 `409 Conflict`와 `checkoutRejectionCode`가 있는 주문 응답을 반환한다. 서버는 먼저 확보된 자원의 해제를 Outbox에 기록한다. 주문을 다시 조회해도 준비 거절 코드를 확인할 수 있다. 결제를 시작하지 않은 채 결제 기한이 지나면 주문은 `EXPIRED`로 종료된다.

기존 Order DB는 이전 버전의 Order를 중지한 뒤 `service/order/src/main/resources/db/order-checkout-schema.sql`과 `service/order/src/main/resources/db/order-refund-schema.sql`을 적용한다. 기존 환불 주문의 원결제 상태를 PAID로 맞추고 환불 기록은 `order_refunds`에서 조회한다.

기존 데이터가 있는 환경은 이전 버전에서 미결제 주문을 완료하거나 만료 처리한 뒤 전환한다. Product DB에 `service/product/src/main/resources/db/product-order-reservation-schema.sql`을 적용하고 Order와 Product를 함께 전환한다. 이 SQL은 기존 확정 참석자 ID를 유지하고 다른 예약 기록을 `products_users`로 옮긴다. 이전 예약 테이블은 이관 원본으로 남는다.

---

### GET `/api/v1/orders`

**Query Parameters**: `status` (OrderStatus, 선택)

**Response** `200 OK`. 응답 본문은 주문 배열이다.

---

## 내부 API (Internal)

| Method | Path | Auth | 설명 |
|--------|------|------|------|
| GET | `/api/v1/orders/{orderId}/payment-amount/validate` | ⚙️ Internal | 결제 금액 검증 |
| POST | `/api/v1/orders/bulk` | ⚙️ Internal | 주문 다건 조회 (정산용) |

---

### DELETE `/api/v1/orders/{orderId}/refund`

환불을 접수해 취소 작업을 저장하고 Payment에 처리를 요청한다. 원결제 상태 PAID는 유지되며, 환불 상태는 취소 내역에 반영된다.

**Response** `202 Accepted`와 환불 진행 정보

---

### GET `/api/v1/orders/{orderId}/refund-info`

취소 ID와 상태(`PROCESSING`, `COMPLETED`, `FAILED`), 환불 비율, PG 및 예치금 환불액을 조회한다.

**Response** `200 OK`
```json
{
  "orderId": "uuid",
  "classStartDate": "2026-09-27",
  "refundProcessedAt": "2026-09-25T10:00:00",
  "refundRate": 0.5,
  "paymentRefundAmount": 15000,
  "depositRefundAmount": 5000,
  "totalRefundAmount": 20000,
  "cancellationId": "uuid",
  "status": "COMPLETED",
  "sellerGrossReversalAmount": 20000
}
```

---

### GET `/api/v1/orders/{orderId}/payment-amount/validate`

필수 파라미터는 `paymentId`(UUID), `userId`(UUID), `amount`(BigDecimal)다.

**Response** `200 OK`
```json
{
  "valid": true
}
```

---
