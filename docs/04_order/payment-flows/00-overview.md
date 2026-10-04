# 주문에서 결제까지

상품과 예치금 정보를 조회해 견적을 표시한다. 고객이 금액을 확인하면 주문 ID를 먼저 발급한 뒤 같은 주문 ID로 좌석, 예치금과 결제를 준비한다. 결제 결과가 늦게 도착하는 경우 주문 복구 스케줄러와 결제 조회가 진행을 이어간다.

- [주문 생성과 결제 준비](01-order-create.md)
- [결제 승인과 자원 확정](02-payment-success.md)
- [결제 실패와 자원 해제](03-payment-failed.md)
- [미결제 주문과 만료](04-payment-not-completed.md)
- [재실행과 이벤트 전달](payment-reliability.md)
