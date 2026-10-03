# 정산 서비스

정산 API는 Kafka 결제·환불 이벤트를 적재하고 판매자의 정산을 조회한다. 정산 배치는 별도 프로세스에서 실행하며 API와 같은 정산 DB를 사용한다.

## 배치 실행

저장소 루트에서 정산 대상 월을 지정한다. 개발 환경은 [서비스 배포 구조](../12_k3s/k3s-service-deployment-structure.md#서비스별-데이터베이스와-정산-배치)를 참고한다.

```sh
docker compose --profile apps run --rm --build settlement-batch \
  --settlement.batch.job=calculate --settlement.batch.month=2026-09
```

| 실행 명령 | 역할 |
| --- | --- |
| `calculate` | 일별 결제·환불 대상의 수수료와 정산 금액을 계산 |
| `recalculate`, `adjust` | 기존 계산 실행을 다시 처리하거나 누락된 거래를 정산에 반영 |
| `aggregate`, `aggregate-redis` | SQL 또는 Redis로 판매자별 월 합계와 요율별 명세를 집계 |
| `transfer`, `transfer-parallel` | 상계 후 지급대행 요청을 준비하고 전송 |
| `transfer-reconcile` | 웹훅을 반영하고 미확정 지급의 접수 및 최종 상태를 확인 |
| `transfer-audit` | 지급일 기준 외부 내역과 내부 지급 기록을 대사 |

Redis 집계를 실행할 때는 `redis-aggregation` 프로필을 활성화한다. 로컬 모의 지급대행 서버는 다음과 같이 실행한다.

```sh
./gradlew :service:toss-payout-mock:bootRun
```

모의 서버는 기본 9006번 포트에서 실행되며 지급 요청과 결과를 기본으로 로컬 H2 파일에 저장한다. `TRANSFER_MOCK_DB_URL`을 지정하면 PostgreSQL을 사용한다. 장애 시나리오는 `MOCK_PAYOUT_SCENARIO`와 `MOCK_PAYOUT_*_MS` 설정으로 재현할 수 있다.

## 관련 자료

- [API 명세](../00_api-spec/06-settlement.md)
- [정산 배치 구현](../../service/settlement/batch/src/main/java/jabaclass/settlement/infrastructure/batch)
- [정산 배치 로그와 알림](../12_k3s/k3s-monitoring.md#정산-배치-실패-알림)
- [월 정산 부하 실험 스크립트](../../scripts/settlement_benchmark_job2_shared_db.py)

[배치 흐름](batch-flow.md), [엔티티](entities.md), [서비스 API](api.md)는 모듈 분리 전 구조를 설명한다. [정산 대상 적재](target-ingestion.md)에서 원천 이벤트 흐름을 확인할 수 있다.
