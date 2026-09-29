# 월 정산 집계 중 온라인 업무 지연 측정

6월 정산을 집계하는 동안 판매자는 3~5월 정산 내역을 열고, 7월 결제·환불이 도착하고, 이전에 송금한 건의 지급 결과도 들어온다고 가정한다. 서로 같은 PostgreSQL을 사용한다. 월 집계가 없을 때를 기준으로 세 업무 각각의 지연과 처리 성공률을 비교한다.

## 비교 조건

| 조건 | 온라인 트래픽 | 월 집계 |
| --- | --- | --- |
| A | 판매자 조회 + 타겟 적재 + 지급 웹훅 | 대조군, 온라인 업무만 실행 |
| B | A와 동일 | PostgreSQL에서 정산 ID 500개씩 읽어 정산 ID와 적용 요율별 GROUP BY + SUM |
| C | A와 동일 | PostgreSQL 상세 커서 → 1,000건씩 Redis Lua BITFIELD로 정산 슬롯별 요율 집계 → 500개 슬롯씩 조회해 월 합계와 명세를 PostgreSQL에 저장 |

실험은 같은 시드를 한 번 적재한 후 매 실행에 복제한다. PostgreSQL은 조건마다 재시작한다. 호스트 파일 캐시와 발열은 남을 수 있어 3회 반복 시 순서를 ABC, BCA, CAB로 돌린다. PostgreSQL 컨테이너는 2 CPU·4 GiB다. 세 조건 모두 API 최대 커넥션은 기본 10개이며 실행 시 Prometheus에서 설정값을 확인한다. 웹훅 워커와 월 집계는 별도 프로세스다. C는 Redis 컨테이너 1 CPU·1 GiB와 지연 프록시를 추가로 사용한다. 실제 프록시 경유 RTT는 케이스의 `redis-network.json`에 남는다.

- **판매자 조회**는 실제 보고서 API에서 지난 3개월의 일별 정산 통계와 첫 페이지 최대 20행을 읽는다. DB 집계 쿼리를 세 조건에서 동일하게 사용한다. 기본 2,000명의 표본 중 거래가 많은 판매자에게 5번 중 1번을 배정한다. 이 판매자는 추가 결제가 월 2,500~3,999건이다. 조회 30 RPS 기준 대형 판매자 조회는 약 6 RPS, 나머지 판매자 조회는 약 24 RPS다.
- **타겟 적재**는 벤치마크 전용 HTTP 입구가 실제 결제·환불 등록 서비스를 호출한다. 응답 시간에 정산 DB 저장이 포함된다. Kafka 브로커, 컨슈머 스케줄링 및 오프셋 지연은 측정 범위 밖이다.
- **지급 웹훅**은 테스트용 서명을 붙여 실제 수신 API를 호출한다. 별도 워커가 실제 inbox 처리 로직을 실행한다. HTTP 수신 성공, 지급과 정산의 상태 반영 시간, 구간 종료 시점의 미처리 건수를 각각 기록한다. 실제 송금 요청은 발생하지 않는다.
- 쓰기 요청은 10번 중 한 번 동일 이벤트를 재전달한다. 사전 점검에서는 결제와 환불이 각각 한 행만 생성되는지, 동일 웹훅을 두 번 보내도 지급과 정산이 완료되는지 확인한다. B와 C는 실행 후 판매자별 건수·기준액·수수료·순정산액을 시드 참값과 대조한다.

판매자 보고서는 기존 금액·건수와 함께 기간 카드 및 일별 표에서 실제 판매된 클래스 수를 각각 집계한다. 수수료 명세는 별도 월 정산 기능이다. B와 C 모두 Job 1이 거래 시점에 기록한 적용 요율로 상세를 묶어 기준액, 수수료, 거래 수를 월 정산과 같은 트랜잭션에서 저장한다. 측정 후 두 조건 각각의 명세를 시드에서 계산한 모든 (정산 ID, 요율)과 대조한다. 누락, 초과 또는 금액 차이가 있으면 실험을 실패 처리한다. 각 실행의 `fee-verification.json`에 명세 행 수와 불일치 수를 남긴다.

## 실행 순서

1. 6월 계산 상세와 월 정산 행, 3~5월 판매자 통계용 거래, 지급 완료 웹훅을 받을 이전 월 정산을 준비한다. 원천 타겟을 실제 테이블에 한 번 적재한다. 적재가 끝나면 타겟과 계산 상세의 인덱스 및 유니크 제약을 일괄 생성하고 원래 정의와 대조한다. 조건을 시작할 때마다 이 시드 DB에서 실행용 DB를 복제한다.
2. 정산 API와 지급 웹훅 워커를 띄운다. 첫 페이지 조회, 결제·환불 이벤트 중복 처리, 웹훅이 지급 및 정산 상태까지 바꾸는지 확인한다.
3. k6가 세 가지 요청을 지정한 초당 요청률로 동시에 보내고, 준비 시간이 지나면 측정을 시작한다. A는 온라인 업무만 설정한 관측 시간 동안 실행한다. B·C는 온라인 요청이 계속 들어오는 동안 Job 2를 실행하고 배치가 끝날 때까지 기다린다.
4. 측정 구간 안에서 시작한 요청의 응답을 수집하고 DB 지표를 저장한다. B·C는 월 정산 결과를 참값과 대조한다. A·B·C가 끝나면 공통 관측 구간과 각 조건의 전체 구간을 비교한다.

배치 실행에는 스크립트의 종료 제한 시간이 없다. k6의 고정 요청률 실행기는 문법상 `duration`이 필요해 8,760시간을 넣고, 스크립트가 실제 케이스 종료에 맞춰 프로세스를 정리한다. 본측정은 고유 지급 건 10만 개를 준비한다. 더 긴 실행을 예상하면 `--webhook-fixtures`로 공급량을 늘릴 수 있다. 고유 지급 건이 소진된 실행은 신규 웹훅 부하를 충족하지 못한 것으로 표시되고 비교를 실패 처리한다.

## 실행

저장소 루트에서 실행한다. Docker와 Java/Gradle 빌드 환경이 필요하다. 새 Compose 프로젝트에서 시드 DB와 실행용 복제본이 동시에 존재하므로 대규모 실행 전 Docker 디스크 여유 공간을 확인한다. 시드·복제 시간은 배치 실행 시간에 포함하지 않는다. 시드 실행 중에는 60초마다 PostgreSQL의 현재 쿼리를 출력한다. 인덱스 재생성 시간은 `prepare/seed-index-timing.json`에 기록한다.

소규모 연결 확인은 다음 명령을 사용한다.

```sh
python3 scripts/settlement_benchmark_job2_shared_db.py \
  --rows 10000 --sellers 1000 --previous-rows 2000 --stats-sellers 100 \
  --stats-rps 3 --target-rps 2 --webhook-rps 1 \
  --warmup-seconds 5 --idle-seconds 20 --repeat 1
```

다음 명령은 월 상세 1,000만 건으로 A/B/C를 각각 세 번 실행한다. 명령 끝에 `--dry-run`을 붙이면 Docker를 띄우기 전에 날짜, 이벤트 수, API 경로 및 설정을 확인할 수 있다.

```sh
python3 scripts/settlement_benchmark_job2_shared_db.py \
  --month 26-06 --seed 202606 --rows 10000000 --sellers 1000000 \
  --previous-rows 1250000 --stats-sellers 2000 \
  --stats-rps 30 --large-seller-every 5 --target-rps 10 --webhook-rps 5 \
  --api-pool-size 10 --api-deadline-ms 5000 --acquire-timeout-ms 5000 \
  --warmup-seconds 30 --idle-seconds 300 --repeat 3
```

기본 Redis 구현인 `bitfield-fee-range`는 각 정산 슬롯에 UUID와 첫 요율의 집계값을 함께 저장한다. 다음 요율은 실제로 등장할 때만 고정 길이 레코드를 추가한다. 저장 단계는 500개 정산의 요율별 명세를 읽고 월 합계를 계산한다. 기존 요율 Hash 구현을 다시 측정하려면 `--redis-implementation bitfield-range`를 지정한다.

두 Redis 구현의 메모리와 결과 조회 시간을 같은 부하에서 비교하려면 `--redis-implementation bitfield-fee-range bitfield-fee-scan`을 지정한다. `bitfield-fee-scan`은 UUID를 슬롯 Hash에 두고 기본 및 추가 요율 레코드를 각각 28바이트로 저장한다. HSCAN으로 슬롯을 읽을 때 중복을 제거하고, 최대 500개 슬롯의 요율 레코드를 조회 Lua 한 번으로 받는다. 비교 결과의 `redis_peak_memory_bytes`와 `redis_result_reader_ms`에서 서버 피크 메모리와 배치 Reader 누적 시간을 확인한다.

## 판독


기본 출력 경로는 `build/settlement-benchmark/job2-shared-db/<실행 ID>/`이다.

| 결과 | 읽는 방법 |
| --- | --- |
| `impact-vs-idle.csv` | 같은 회차·같은 업무의 A 대비 p95 증가량, 성공 RPS 변화, 5초 초과 건수 차이, 오류와 발행하지 못한 요청을 확인한다. |
| `api-comparison.csv`, `api-timeline.csv` | A/B/C의 시작부터 같은 길이인 `common`과 각 조건 전체인 `entire`를 구분한다. 30초 단위로 지연이 지속된 시간도 확인한다. 지연은 요청을 시작한 시각에 귀속하며, 구간 안에 시작해 종료 후 타임아웃된 응답도 포함한다. |
| `seller-tier-comparison.csv` | 대형·활성·일반 판매자 그룹별로 실제 시작한 조회의 응답 p95·p99, 실패, 5초 초과 건수를 확인한다. k6가 시작하지 못한 요청은 판매자 그룹이 배정되기 전이므로 전체 API 결과에 기록한다. |
| `hikari-comparison.csv` | API의 커넥션 평균 점유 시간, 획득 대기 시간, 대기자가 관측된 샘플 비율, 실제 풀 타임아웃을 비교한다. p95 버킷은 관측 상한이다. |
| `pg-database-comparison.csv` | 판매자 통계 SQL 평균 시간, 초당 블록 읽기, I/O 대기 세션, SUM 호출 빈도와 PostgreSQL CPU 피크를 함께 본다. CPU 100%는 코어 하나이며 cgroup 수치를 읽을 수 있는 환경에서 기록한다. |
| `webhook-comparison.csv` | 실제 지급 반영까지의 p95와 미처리 잔량을 함께 본다. p95는 수집 시점에 성공적으로 반영된 건 기준이다. |
| `db-comparison.csv`, 케이스별 `db-sql-stages.csv` | 배치 시간, WAL, 체크포인트, Redis 피크 메모리와 SQL 유형별 비용을 확인한다. DB 누적 카운터의 관측 길이는 `db_scope_seconds`에 있다. |

`common`은 세 조건 중 가장 짧은 길이를 사용한다. `entire`에서는 B와 C가 끝날 때까지 각자 다른 수의 요청이 들어온다. 각 구간의 성공 RPS, 지연 비율과 영향을 받은 시간도 함께 본다. `--api-deadline-ms 5000`은 5초 초과 요청을 세는 기준이다. k6 HTTP 타임아웃의 기본값은 60초이며 `--request-timeout-seconds`로 설정한다. 위 본측정 명령의 Hikari 커넥션 획득 제한은 5초이며 세 조건에서 같다. 타임아웃 발생 여부는 Hikari 카운터로 확인한다. 클라이언트가 먼저 포기해도 서버에서는 처리가 이어질 수 있다.

A에서도 대기와 실패가 많으면 해당 요청률에서 온라인 경로 자체의 한계가 드러난 것이다. B에서만 반복적으로 악화되고 C에서 회복되는 지표가 있어야 월 집계 방식 변경으로 줄인 간섭을 설명할 수 있다. B와 C의 온라인 지표가 유사하면 확인된 이점은 배치 자체의 시간과 자원 사용 범위에서 판단한다.

## 최종 비교 실행

판매자 통계의 배치 없는 기준을 확보한 뒤에는 두 Job 2 구현을 직접 비교한다.
판매자 조회는 20·30 RPS, 타겟 적재는 10 RPS, 지급 웹훅은 5 RPS로 요청한다.

```sh
python3 scripts/settlement_benchmark_job2_shared_db.py \
  --skip-idle --stats-rps 20 30 --target-rps 10 --webhook-rps 5 \
  --max-wal-size-gib 4 --api-pool-size 10 --acquire-timeout-ms 5000 \
  --redis-implementation bitfield-fee-scan-ordered \
  --warmup-seconds 30 --cooldown-seconds 180
```

두 방식은 월 정산 합계를 다중 행 `UPDATE`로, 요율별 명세를 다중 행 `INSERT`로 저장한다.
최종 Redis 구현은 정산 UUID를 슬롯 인덱스에 매핑하고 첫 요율과 추가 요율을 28바이트로 저장한다.
정산 UUID를 정렬해 500개씩 PostgreSQL에 반영한다.
`--skip-idle`을 사용하면 공통 구간의 API 지표는 `api-comparison.csv`에서 확인한다.

이미 운영 중인 PostgreSQL 스키마를 사용할 때는 데이터베이스 반영 순서에 맞춰
`settlement-fee-statements.sql`과 `settlement-fee-statement-json.sql`을 적용한다.
