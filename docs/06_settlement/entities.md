# 정산 데이터와 상태

## 원천에서 월 집계까지

| 테이블 | 저장 단위와 책임 |
| --- | --- |
| `settlement_targets` | 결제 또는 환불 원천 한 건. 이벤트 ID, 업무 키, 판매자, 주문, 결제, 상품, 기준 금액, 발생월 및 발생 시각을 보관 |
| `settlement_target_calculations` | 원천별 계산 결과. 적용 요율, 수수료, 순정산액, 원결제 계산 참조, 계산 실행 ID와 월 정산 ID를 보관 |
| `settlement_calculation_runs` | 일배치, 재계산, 누락분 보정 실행의 입력 구간과 완료 여부를 보관 |
| `settlements` | 판매자와 정산월당 한 행. 집계 전 ID를 발급하고 집계 후 기준액, 수수료, 정산액과 지급 상태를 보관 |
| `settlement_fee_statements` | 월 정산 ID와 적용 요율별 기준액, 수수료, 거래 건수 명세. JSON 저장 방식에서는 `settlements.fee_statement_lines`에 명세를 저장 |
| `settlement_offsets` | 당월 지급액과 이전 미회수 금액 사이의 개별 상계 내역 |
| `settlement_offset_results` | 해당 월 정산의 상계 후 지급액 |
| `settlement_batch_locks` | 같은 정산월에서 충돌하는 배치 실행을 제한하는 잠금 |

원천 상태는 `PENDING`, `ON_HOLD`, `INVALID`, `CALCULATED`다. 날짜 기준 일배치는 계산 결과 존재 여부로 이미 계산된 대상을 제외하고, 보류와 무효 판단에도 원천 상태를 사용한다.

## 지급 추적 테이블

| 테이블 | 저장 단위와 책임 |
| --- | --- |
| `settlement_payout_destinations` | 판매자별 활성 지급 목적지 |
| `payout_batches` | 최대 100개 지급 항목을 담는 POST 묶음. 요청 본문, 멱등키, 송금사 연동 범위, 최초 시도와 재시도 시각, 전송 선점을 보관 |
| `payout_items` | 정산 한 건의 지급 시도. 내부 지급 참조, 외부 지급 ID, 금액과 통화, 시도 번호 및 이전 시도 참조를 보관 |
| `payout_status_history` | 지급 항목의 상태 변경 이력. 이전·이후 상태, 변경 경로, 오류 또는 이벤트 ID를 보관 |
| `payout_webhook_inbox` | 수신한 지급 웹훅. 이벤트 ID를 기준으로 재전달을 중복 반영하지 않도록 처리 |
| `payout_submission_pauses` | 지급대행사 호출을 잠시 보류할 때 재개 시각과 복구 확인권을 보관 |
| `payout_reconciliation_findings` | 복구 또는 기간 대사에서 확인된 충돌과 누락을 기록 |

## 지급의 상태 구분

| 상태를 보관하는 곳 | 상태 | 의미 |
| --- | --- | --- |
| 월 정산 | `PREPARING` → `CREATED` → `PENDING` | 월 합계 집계 전, 집계 확정, 지급 시도 이후 결과 대기 |
| 월 정산 | `COMPLETED`, `FAILED`, `NEEDS_REVIEW` | 최종 성공, 확정 실패, 운영 확인 필요. 기존 `UNKNOWN` 정산도 조회 대상에 포함 |
| 지급 묶음 | `PREPARED`, `SENDING`, `ACCEPTED`, `REJECTED`, `UNKNOWN`, `NEEDS_REVIEW` | 대행사에 보낸 POST 묶음의 접수 상태 |
| 지급 항목 | `AWAITING_ACCEPTANCE`, `ACCEPTED`, `PROCESSING`, `SUCCEEDED`, `NOT_ACCEPTED`, `FAILED`, `CANCELED` | 개별 정산의 지급 시도 결과 |

묶음의 멱등키는 같은 POST의 재전송에 사용한다. 항목의 `refPayoutId`는 응답과 외부 목록에서 기존 내부 항목을 찾는 값이다. 외부 지급 ID를 확보한 뒤에는 그 ID로 단건 조회한다.

## 등급과 프로모션

판매자 등급은 판매자와 정산월을 기준으로 관리한다. 등급 수수료 정책과 판매자 프로모션을 참조해 건별 적용 요율을 정하고, 계산 상세에 실제 적용한 정책과 요율을 보존한다.
