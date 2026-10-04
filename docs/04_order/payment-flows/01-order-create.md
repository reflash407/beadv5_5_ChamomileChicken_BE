# 주문 생성과 결제 준비

1. `POST /api/v1/orders/quote`가 최신 일정 가격, 상품 할인 및 예치금 잔액을 사용해 `pgAmount`를 계산한다.
2. 고객이 금액을 확인하면 `requestKey`와 `expectedPgAmount`를 포함해 `POST /api/v1/orders`를 호출한다.
3. Order는 `PENDING` 주문을 커밋하고 최신 견적을 검증한다. 일치하는 금액을 주문에 저장한 뒤 Product 좌석 예약, User 예치금 보류, Payment 결제 준비 순으로 호출한다.
4. Payment는 주문 ID 기준으로 기존 결제와 금액, 결제 수단을 확인한다. PG 금액이 양수면 `READY`, 0원이면 외부 호출 없이 `PAID`로 처리한다.
5. Order는 응답의 결제 ID와 금액을 확인하고 다음 행동을 반환한다. `PG_REQUIRED`이면 결제창을 열고, `WAIT_FOR_ORDER`이면 기존 주문을 다시 조회한다.

같은 요청을 재시도할 때 `requestKey`를 유지한다. 좌석이나 예치금 확보 응답만 유실돼도 각 서비스는 같은 주문 ID를 근거로 기존 요청을 이어서 처리한다.
