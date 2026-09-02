# 토스 지급대행 모의 서버

## Job 3 토스 지급대행 계약

Job 3은 Basic 인증과 JWE를 사용하는 `POST /v2/payouts`, 지급 목록 `GET /v2/payouts`, 단건 `GET /v2/payouts/{id}`를 호출한다. 최대 100건을 한 트랜잭션으로 접수한다. 최초 POST의 응답과 이후 GET의 상태는 별도로 보존한다. 최종 상태는 설정한 수신 URL에도 HMAC 서명으로 보낸다. 모의 서버 실행 값과 장애 재현은 [Job 3 가이드](../../docs/services/settlement/batch/job3.md)를 참고한다.

## 실행

```sh
./gradlew :service:toss-payout-mock:bootRun --offline
```

기본 HTTP 포트는 9006이다. 기본 DB는 실행 디렉터리의 `./data/transfer-mock` H2 파일이며, `TRANSFER_MOCK_DB_URL`로 PostgreSQL에 연결할 수 있다. 요청 묶음의 멱등키와 제출 응답은 `mock_payout_submissions`에, 개별 지급 결과는 `mock_toss_payouts`에 저장한다. 같은 DB로 서버를 다시 시작하면 지급 기록은 유지된다. 응답 지연과 지급 실패는 `MOCK_PAYOUT_SCENARIO`와 `MOCK_PAYOUT_*_MS` 설정으로 재현한다.
