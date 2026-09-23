# Settlement 문서

현재 구현은 [정산 배치 README](../services/settlement/batch/README.md)를 기준으로 확인한다.

| 문서 | 책임 |
|---|---|
| [배치 README·엔티티도·작업도](../services/settlement/batch/README.md) | Job 1 계산 / Job 2 합산 / Job 3 송금·복구 |
| [모든 엔티티 필드](../services/settlement/entities.md) | 원천·계산·월간·송금 시도·정책·잠금 |
| [서비스 로직](../services/settlement/logic.md) | 계층 책임·트랜잭션·상태·장애 흐름 |
| [API·이벤트 계약](../services/settlement/contracts.md) | 실제 요청/응답/조회/재등록 |
| [독립 송금 모의 서버](../../service/toss-payout-mock/README.md) | 실행·별도 DB 멱등성·시나리오·지연 설정 |

이 디렉터리의 기존 api/entities/target-ingestion/batch-flow 문서는 개편 전 자료다. 현재 상태·필드·호출 위치와 혼용하지 않는다. 인덱스 튜닝·Processor 병렬화의 실측 결과는 아직 없다.
