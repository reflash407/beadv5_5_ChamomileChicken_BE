# 결제 실패와 자원 해제

외부 승인 호출이 예외로 끝나면 Payment는 결과를 `UNKNOWN`으로 남긴다. 결제 웹훅 또는 재조회 스케줄러가 저장된 결제 키로 PG 원거래를 확인한다. 결과를 기다리는 동안 Order는 `PENDING`을 유지한다.

PG 조회에서 `ABORTED` 또는 `EXPIRED`가 확인되면 Payment는 결제 실패를 반영한다. Order가 `PAYMENT_FAILED`를 소비하면 연결된 결제 ID를 검증하고 주문을 `FAILED`로 변경한다. 자원 확보를 시작했던 경우 좌석과 보류 예치금 해제를 Outbox에 남긴다.

Product와 User는 주문 ID와 기존 자원 상태를 확인한다. 같은 해제 이벤트를 다시 받아도 이미 해제한 좌석과 잔액을 추가로 되돌리지 않는다.
