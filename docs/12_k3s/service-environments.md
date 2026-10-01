# 서비스 실행 환경

## 데이터베이스 소유권

| 서비스 | 개발 DB | 개발 로그인 |
| --- | --- | --- |
| User | `userdb` | `user_app` |
| Product | `productdb` | `product_app` |
| Order | `orderdb` | `order_app` |
| Payment | `paymentdb` | `payment_app` |
| Settlement API 및 Batch | `settlementdb` | `settlement_app` |
| Admin | `admindb` | `admin_app` |
| AI | `aidb` | `ai_app` |

Gateway는 PostgreSQL을 사용하지 않는다. Admin은 이벤트로 받은 조회 데이터를 자체 DB에 저장한다. 정산 API와 Batch는 같은 정산 데이터를 다루는 두 실행 모듈이다.

## Docker Compose

`docker compose up -d`는 인프라만 실행한다. 애플리케이션까지 실행하려면 Java 21로 JAR을 만든 뒤 `apps` 프로필을 켠다.

```sh
./gradlew :api-gateway:bootJar :service:user:bootJar :service:product:bootJar \
  :service:order:bootJar :service:payment:bootJar :service:settlement:bootJar \
  :service:admin:bootJar :service:ai:bootJar
docker compose --profile apps up -d --build
```

로컬 앱 진입점은 `http://localhost:8080`이다. 컨테이너는 Compose 서비스 이름으로 서로 호출한다. JVM을 호스트에서 직접 실행할 때는 `dev` 프로필의 localhost 주소를 쓴다. Kafka는 컨테이너에서 `kafka:29092`, 호스트에서 `localhost:9092`로 연결한다. `.env.example`을 복사해 호스트 포트나 개발용 외부 서비스 설정을 바꿀 수 있다. 소셜 로그인, 토스, OpenAI와 S3 기능을 실제 호출하려면 해당 환경의 자격 증명을 주입한다.

로컬 PostgreSQL 서버 하나에 DB와 로그인 역할 7개를 초기 생성한다. 각 로그인 역할은 자기 DB의 소유자이며 다른 서비스 DB의 연결 권한은 부여받지 않는다. `aidb`에는 `vector` 확장을 설치한다. DB 생성 스크립트는 새로운 `service_postgres_data` 볼륨에서 최초 부팅할 때 실행한다. 이미 데이터가 있는 로컬 DB의 비밀번호는 PostgreSQL에서 변경한 뒤 Compose 환경 변수와 맞춘다. Compose 앱에서 활성화한 Hibernate `update`는 개발용이다.

정산 배치는 API가 준비된 뒤 별도 프로세스로 실행한다.

```sh
docker compose --profile apps run --rm --build settlement-batch \
  --settlement.batch.job=calculate --settlement.batch.month=2026-12
```

`aggregate`와 `aggregate-redis`에는 종료된 정산월을 지정한다.

## Kubernetes

배포 워크로드는 `prod` 프로필로 시작한다. 기존 환경 배포 워크플로의 서비스별 Secret에 다음 키를 지정한다.

```dotenv
DB_URL=jdbc:postgresql://<database-host>:5432/orderdb
DB_USER=order_app
DB_PASSWORD=<database-password>
```

위 값은 `ORDER_SECRET_ENV`의 형식 예시다. 같은 형식으로 `USER_SECRET_ENV`, `PRODUCT_SECRET_ENV`, `PAYMENT_SECRET_ENV`, `SETTLEMENT_SECRET_ENV`, `ADMIN_SECRET_ENV`, `AI_SECRET_ENV`에 해당 DB를 지정한다. DB 호스트는 서비스별 관리형 DB 엔드포인트나 클러스터 내부의 PostgreSQL Service를 사용할 수 있다. DB 스키마를 준비한 뒤 앱을 배포하고, 공통 설정에는 서비스 DNS, Kafka 주소 등 인프라 연결 정보를 둔다. 앱 풀 크기는 필요할 때 `DB_POOL_SIZE`와 `DB_MIN_IDLE`로 조정한다. 클러스터 내 PostgreSQL을 운영한다면 StatefulSet의 서버 관리자 계정은 `postgres-admin-secret`에 `POSTGRES_USER`와 `POSTGRES_PASSWORD`로 지정한다.

기존 공용 DB에 데이터가 있다면 각 도메인의 스키마와 데이터를 해당 DB로 이관하고, 접속과 롤백 경로를 확인한 뒤 워크로드를 전환한다. StatefulSet의 관리자 Secret에는 기존 인스턴스의 자격 증명을 넣는다. AI DB는 `vector` 확장이 필요하다. 정산 배치는 정산 테이블과 Spring Batch 메타데이터 스키마를 준비하고 시작한다.

정산 배치 이미지는 `service/settlement/batch/Dockerfile`로 빌드한다. `SETTLEMENT_BATCH_IMAGE`, `SETTLEMENT_JOB`, `SETTLEMENT_MONTH`를 지정한 관리 환경에서는 아래 명령으로 실행마다 Kubernetes Job을 만들 수 있다.

```sh
envsubst '${SETTLEMENT_BATCH_IMAGE} ${SETTLEMENT_JOB} ${SETTLEMENT_MONTH}' \
  < .github/k3s/settlement-batch-job.yml | kubectl create -f -
```
