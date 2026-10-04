# 잡아클래스 ERD 문서

## 목차

1. [ERD 원본](#1-erd-원본)
2. [Mermaid ERD 상세](#2-mermaid-erd-상세)
    - [User / Deposit 서비스](#21-user--deposit-서비스)
    - [Product 서비스](#22-product-서비스)
    - [주문, 결제, 환불](#23-주문-결제-환불)
    - [정산](#24-정산)
    - [File 서비스](#25-file-서비스)
    - [Outbox / 멱등성 이벤트 테이블](#26-outbox--멱등성-이벤트-테이블)

---

## 1. ERD 원본

> ERD : [ERD.md](ERD.md)

---

## 2. Mermaid ERD 상세

> **표기 규칙**
> - `PK` : Primary Key
> - `FK` : Foreign Key (논리적 참조, 물리적 FK 미설정)
> - ENUM 값은 컬럼 주석에 명시

---

### 2.1 User / Deposit 서비스

```mermaid
erDiagram
    users {
        UUID id PK
        VARCHAR_50 name "이름"
        VARCHAR_320 email "UNIQUE"
        VARCHAR_255 password "패스워드"
        VARCHAR_20 phone "전화번호"
        VARCHAR_20 role "USER | SELLER | ADMIN, DEFAULT USER"
        VARCHAR_255 social_login_type "소셜로그인종류 (nullable)"
        VARCHAR_255 social_login_id "소셜로그인ID (nullable)"
        BIG_DECIMAL deposit "예치금, DEFAULT 0"
    }

    deposit_histories {
        UUID id PK
        UUID payment_id FK "결제 ID (nullable)"
        UUID user_id FK "유저 ID"
        BIG_DECIMAL amount "금액"
        VARCHAR_10 change_type "CHARGE | PAYMENT | REFUND"
        VARCHAR_10 deposit_status "PENDING | COMPLETED | FAILED"
    }

    deposit_holds {
        UUID id PK "주문 ID"
        UUID user_id FK "고객 ID"
        NUMERIC amount "보류 금액"
        TIMESTAMP payment_deadline "결제 기한"
        VARCHAR status "HELD / CAPTURED / RELEASED / REFUNDED"
    }

    user_activities {
        UUID id PK
        UUID user_id FK "사용자 ID"
        UUID product_id FK "상품 ID"
        VARCHAR_20 action_type "VIEW | WISHLIST | ORDER"
        TIMESTAMP_6 created_at "생성 일시"
    }

    user_processed_events {
        UUID id PK
        DATETIME processed_at "처리 일시"
    }

    users ||--o{ deposit_histories: "1:N"
    users ||--o{ deposit_holds: "1:N"
    users ||--o{ user_activities: "1:N"
```

---

### 2.2 Product 서비스

```mermaid
erDiagram
    products {
        UUID id PK
        UUID seller_id FK "판매자 ID"
        VARCHAR_100 title "제목"
        INT total_capacity "총인원"
        VARCHAR description "설명"
        UUID description_image_id FK "설명이미지 ID (nullable)"
        BIG_DECIMAL price "가격"
        VARCHAR_20 status "ENABLE | DISABLE"
        VARCHAR_255 road_address "도로명 주소 (nullable)"
        VARCHAR_255 detail_address "상세 주소 (nullable)"
        VARCHAR_10 zip_code "우편 번호 (nullable)"
        BIG_DECIMAL latitude "위도 (nullable)"
        BIG_DECIMAL longitude "경도 (nullable)"
    }

    products_schedule {
        UUID id PK
        UUID product_id FK "상품ID"
        DATE available_date "예약 가능 날짜"
        TIME start_time "시작 시간"
        TIME end_time "종료 시간"
        VARCHAR_20 schedule_status "FULL | AVAILABLE | PENDING | CLOSED"
        INT stock "재고"
    }

    products_users {
        UUID order_id UK "주문 ID (기존 예약은 nullable)"
        UUID id PK
        UUID product_schedule_id FK "상품 스케줄 id"
        UUID buyer_id FK "구매자 ID"
        INT total_purchase_count "총 구매 인원수"
        VARCHAR_20 purchase_status "RESERVED | CONFIRMED | RELEASED | REFUNDED"
        INTEGER stock_recovery_status "재고 복구 상태 (nullable)"
    }

    product_reviews {
        UUID id PK
        UUID product_id FK "상품 id"
        UUID author_id FK "작성자"
        TINYINT rating "별점, 1~5"
        VARCHAR_1000 content "내용 (nullable)"
    }

    product_like {
        UUID id PK
        UUID user_id FK "사용자ID"
        UUID product_schedule_id FK "상품 일시ID"
        TINYINT quantity "수량"
    }

    product_embeddings {
        UUID id PK
        VARCHAR_255 title "제목 (nullable)"
        TEXT description "설명 (nullable)"
        NUMERIC_38_2 price "가격 (nullable)"
        VARCHAR_255 road_address "도로명 주소 (nullable)"
        VARCHAR_255 status "상태 (nullable)"
        INTEGER popularity "인기도 (nullable)"
        VECTOR_768 embedding "벡터"
    }

    product_processed_events {
        UUID idempotent_key PK "멱등키"
        UUID saved_at "저장 시간"
    }

    products ||--o{ products_schedule: "1:N"
    products_schedule ||--o{ products_users: "1:N"
    products ||--o{ product_reviews: "1:N"
    products ||--o{ product_like: "1:N"
```

---

### 2.3 주문, 결제, 환불

관계선은 서비스 사이의 논리 식별자 연결을 포함한다.

```mermaid
erDiagram
    orders {
        UUID id PK
        UUID user_id
        UUID product_schedule_id
        string request_key
        numeric total_amount
        numeric deposit_amount
        numeric pg_amount
        UUID payment_id
        string status
    }
    order_refunds {
        UUID id PK
        UUID order_id UK
        numeric pg_refund_amount
        numeric deposit_refund_amount
        string status
    }
    payments {
        UUID id PK
        UUID order_id UK
        numeric pg_amount
        string payment_key
        string status
    }
    payment_cancellations {
        UUID id PK
        UUID payment_id
        numeric pg_refund_amount
        string status
    }
    payment_status_history {
        UUID payment_id
        UUID cancellation_id
        string previous_status
        string next_status
    }
    orders ||--o| order_refunds : "주문의 환불"
    orders ||--o| payments : "주문 ID와 결제 ID"
    payments ||--o{ payment_cancellations : "PG 취소 기록"
    payments ||--o{ payment_status_history : "상태 이력"
```

[주문 상태](../04_order/order.md#주문-상태와-재개)와 [결제 및 취소 상태](../05_payment/payment.md#저장되는-상태)에서 각 상태의 책임을 설명한다.

---

### 2.4 정산

```mermaid
erDiagram
    settlement_targets ||--o| settlement_target_calculations : "원천별 결과"
    settlement_calculation_runs ||--o{ settlement_target_calculations : "계산 실행"
    settlements ||--o{ settlement_target_calculations : "월 집계 상세"
    settlements ||--o{ settlement_fee_statements : "요율별 명세"
    settlements ||--o{ payout_items : "지급 시도"
    payout_batches ||--o{ payout_items : "요청 묶음"
    payout_items ||--o{ payout_status_history : "상태 이력"
```

나머지 적재, 상계, 복구 및 지급 대사 테이블은 [정산 엔티티 문서](../06_settlement/entities.md)에 정리되어 있다.

---

### 2.5 File 서비스

```mermaid
erDiagram
    files {
        UUID id PK
        TEXT storage_path "저장 PATH"
        DOUBLE file_size "파일 사이즈"
        TEXT original_file_name "파일 원본명 (nullable)"
        VARCHAR_20 storage_status "성공 | 실패 (nullable)"
    }
```

---

### 2.6 Outbox / 멱등성 이벤트 테이블

> 각 서비스의 Transactional Outbox 패턴 및 Kafka 멱등성 처리용 테이블

```mermaid
erDiagram
    order_outbox_events {
        UUID id PK
        VARCHAR aggregate_type "애그리거트 유형"
        VARCHAR aggregate_id "애그리거트 ID"
        VARCHAR event_type "이벤트 타입"
        TEXT event_body "이벤트 본문"
        VARCHAR outbox_status "PENDING | SENDING | PUBLISHED | FAILED"
        INTEGER retry_count "재시도 횟수"
        DATETIME last_tried_at "마지막 시도 일시"
        DATETIME created_at "생성 일시"
        DATETIME updated_at "수정 일시"
    }

    payment_outbox_events {
        UUID id PK
        VARCHAR aggregate_type "애그리거트 유형"
        VARCHAR aggregate_id "애그리거트 ID"
        VARCHAR event_type "이벤트 타입"
        TEXT event_body "이벤트 본문"
        VARCHAR outbox_status "PENDING | SENDING | PUBLISHED | FAILED"
        INTEGER retry_count "재시도 횟수"
        DATETIME last_tried_at "마지막 시도 일시"
        DATETIME created_at "생성 일시"
        DATETIME updated_at "수정 일시"
    }

    product_outbox_events {
        UUID id PK
        VARCHAR aggregate_type "애그리거트 유형"
        VARCHAR aggregate_id "애그리거트 ID"
        VARCHAR event_type "이벤트 타입 (EsEventType)"
        LOB event_body "이벤트 본문"
        VARCHAR outbox_status "OutboxStatus"
        INTEGER retry_count "재시도 횟수"
        DATETIME last_tried_at "마지막 시도 일시"
        DATETIME created_at "생성 일시"
        DATETIME updated_at "수정 일시"
        DATETIME deleted_at "삭제 일시"
    }

    admin_outbox_events {
        UUID id PK
        VARCHAR aggregate_type "애그리거트 유형"
        VARCHAR aggregate_id "애그리거트 ID"
        VARCHAR event_type "이벤트 타입 (EsEventType)"
        LOB event_body "이벤트 본문"
        VARCHAR outbox_status "OutboxStatus"
        INTEGER retry_count "재시도 횟수"
        DATETIME last_tried_at "마지막 시도 일시"
        DATETIME created_at "생성 일시"
        DATETIME updated_at "수정 일시"
    }

    order_processed_events {
        UUID idempotent_key PK "멱등키"
        UUID saved_at "저장 시간"
    }

    product_processed_events {
        UUID idempotent_key PK "멱등키"
        UUID saved_at "저장 시간"
    }

    user_processed_events {
        UUID id PK
        DATETIME processed_at "처리 일시"
    }
```

---

## 서비스별 테이블 매핑 요약

| 서비스        | 테이블                                                                                                                                                                                                                                           |
|------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| user       | `users`, `user_activities`, `user_processed_events`                                                                                                                                                                                           |
| deposit    | `deposit_histories`, `deposit_holds`                                                                                                                                                                                                       |
| product    | `products`, `products_schedule`, `products_users`, `product_reviews`, `product_like`, `product_embeddings`, `product_processed_events`                                                                                                         |
| order      | `orders`, `order_refunds`, `order_processed_events`                                                                                                                                                                                                            |
| payment    | `payments`, `payment_cancellations`, `payment_status_history`, `deposit_payments`                                                                                                                                                                                                                         |
| settlement | `settlements`, `payout_batches`, `payout_items`, `payout_status_history`, `settlement_targets`, `settlement_target_calculations`, `seller_grade_policies`, `seller_grades`, `settlement_promotions`, `seller_promotions`, `settlement_payout_destinations`, `settlement_batch_locks` |
| file       | `files`                                                                                                                                                                                                                                       |
| outbox     | `order_outbox_events`, `payment_outbox_events`, `product_outbox_events`, `admin_outbox_events`                                                                                                                                                |
