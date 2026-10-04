# 06. 정산 API

## 정산 조회

| 메서드와 경로 | 입력 및 역할 |
| --- | --- |
| GET `/api/v1/settlements` | `month`로 월별 정산 조회 |
| GET `/api/v1/settlements/ready` | `month`로 `CREATED` 정산 조회 |
| GET `/api/v1/settlements/{settlementId}` | 확정 금액이 있는 정산 단건 조회 |
| GET `/api/v1/settlements/me` | 로그인 판매자의 정산 목록. `page` 기본 0, `size` 기본 20 |
| GET `/api/v1/settlements/me/{settlementId}/details` | 판매자 소유 정산의 계산 상세. `page` 기본 0, `size` 기본 20 |
| GET `/api/v1/settlements/me/{settlementId}/fees` | 판매자 소유 정산의 적용 요율별 기준액, 수수료와 거래 건수 |

판매자 조회의 소유자는 JWT에서 전달된 사용자 식별자로 확인한다. 전체 조회와 단건 조회의 Gateway 접근 권한은 [게이트웨이 설정](../00_auth/api-gateway.md)을 참고한다.

## 판매자 통계

`GET /api/v1/settlements/me/report`는 기간 요약과 현재 페이지의 기간별 행을 반환한다. `GET /api/v1/settlements/me/report/rows`는 목록을 이동할 때 기간별 행만 반환한다.

| 파라미터 | 설명 |
| --- | --- |
| `from`, `to` | 필수 조회 시작·종료일. `yyyy-MM-dd` |
| `period` | `DAY`, `WEEK`, `MONTH`. 기본 `DAY` |
| `page` | 0부터 시작하는 페이지 |
| `size` | 1~100, 기본 20 |

첫 조회 응답의 `page.totalPeriods`에는 전체 기간 행 수가 들어 있다. 요약과 기간별 행에는 `paymentCount`, `refundCount`, `calculationCompletedCount`, `sellingClassCount`, `paymentBase`, `refundBase`, `feeAmount`, `netAmount`를 포함한다. 전체 응답의 `calculatedThrough`는 공개 가능한 완료 계산 범위다. 기간·페이지가 잘못되면 `400`, 조회 구간을 재계산 중이면 `503`을 반환한다.

## 관리자 지급

| 메서드와 경로 | 역할 |
| --- | --- |
| GET `/api/v1/internal-batch/settlements/{id}/transfer-attempts` | 해당 정산의 지급 시도를 페이지 단위로 조회 |
| POST `/api/v1/internal-batch/settlements/{id}/transfer-check` | 내부에 기록된 정산 상태를 조회 |
| POST `/api/v1/internal-batch/settlements/{id}/transfer-retry` | 재지급 가능한 실패 건을 다음 지급 실행 대상으로 등록 |

재지급 등록에서는 기존 지급 상태와 현재 시도를 검증한다. 다음 지급 배치에서 별도 지급 시도를 만든다.

## 지급대행 웹훅

`POST /api/v1/settlements/webhooks/toss-payout`은 `payout.changed` 이벤트를 받는다. `tosspayments-webhook-transmission-time`과 `tosspayments-webhook-signature`로 원문 서명을 검증하고, 이벤트 ID 기준으로 inbox에 저장한다. `200 OK`는 수신 결과이며 개별 지급의 최종 상태는 복구 배치가 반영한다.

배치 명령과 처리 흐름은 [정산 서비스](../06_settlement/settlement.md)를 참고한다.
