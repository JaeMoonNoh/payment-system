# 결제 서버 백엔드 포트폴리오

## 프로젝트 개요

이 프로젝트는 Kotlin + Spring Boot + JPA 기반의 결제 코어 서버입니다.

단순히 결제 요청을 받고 성공/실패를 저장하는 CRUD 서버가 아니라, 실제 결제 도메인에서 자주 발생하는 정합성 문제를 상태 머신, 트랜잭션 경계 분리, 보정 워커, 웹훅 보안, 포트/어댑터 구조로 방어하는 데 초점을 두었습니다.

핵심 목표는 다음과 같습니다.

- 외부 PG 지연이 내부 DB 커넥션 고갈로 번지지 않게 한다.
- PG timeout, fake 404, webhook race, 망취소 실패 같은 애매한 상태를 즉시 실패로 덮지 않는다.
- 자동 복구 가능한 결제는 worker가 복구하고, 자동화 한계를 넘은 결제는 운영 개입 상태로 격리한다.
- 도메인 로직은 Spring, JPA, Toss API에 직접 의존하지 않게 분리한다.
- Mocking 라이브러리 중심이 아니라 Fake 객체 기반의 상태 검증 테스트로 핵심 도메인을 검증한다.

## 한 줄 소개

외부 PG와 내부 DB를 하나의 트랜잭션으로 묶을 수 없는 결제 도메인의 한계를 인정하고, `PENDING` 저장, 외부 호출 분리, 조건부 상태 반영, 보정 워커, 웹훅 멱등성으로 결제 정합성을 방어한 백엔드 프로젝트입니다.

## 사용 기술

- Kotlin
- Spring Boot
- Spring Web
- Spring Data JPA
- PostgreSQL
- Flyway
- Resilience4j
- Testcontainers
- JUnit 5
- MockRestServiceServer

## 전체 아키텍처

이 프로젝트는 Domain Core가 외부 기술을 직접 알지 않도록 Port Interface를 사이에 두었습니다.

```mermaid
flowchart LR
    Client["Client"]

    subgraph App["Payment Application"]
        Controller["Controller Layer"]

        subgraph Domain["Domain Core"]
            Core["Payment Service<br/>Workers<br/>Webhook Sync<br/>State Machine"]
        end

        subgraph Port["Port Interfaces"]
            Gateway["PaymentGatewayPort"]
            Repository["PaymentRepositoryPort"]
            Alert["PaymentAlertPort"]
        end

        subgraph Adapter["Infrastructure Adapters"]
            Toss["TossPgAdapter"]
            Jpa["JpaPaymentRepositoryAdapter"]
            LogAlert["LoggingPaymentAlertAdapter"]
        end
    end

    subgraph External["External Systems"]
        PG["Toss Payments"]
        DB["PostgreSQL"]
        Ops["Ops Alert Channel"]
    end

    Client --> Controller
    Controller --> Core

    Core --> Gateway
    Core --> Repository
    Core --> Alert

    Gateway --> Toss --> PG
    Repository --> Jpa --> DB
    Alert --> LogAlert --> Ops
```

### 설계 의도

결제 도메인은 외부 PG, DB, 웹훅, 배치 worker가 동시에 같은 결제 건을 건드릴 수 있습니다. 따라서 특정 기술에 도메인 로직이 묶이면 테스트가 어려워지고, 정합성 정책이 인프라 코드 곳곳에 흩어집니다.

그래서 도메인 계층은 다음 포트만 바라보게 했습니다.

| Port | 역할 |
|---|---|
| `PaymentGatewayPort` | PG 승인, PG 단건 조회, PG 취소 호출 경계 |
| `PaymentRepositoryPort` | 결제 저장, 조건부 상태 업데이트, worker 선점 경계 |
| `PaymentAlertPort` | 수동 개입이 필요한 결제에 대한 운영 알림 경계 |

실제 구현은 adapter가 담당합니다.

| Adapter | 역할 |
|---|---|
| `TossPgAdapter` | Toss Payments API 호출, 응답 매핑, resilience 정책 적용 |
| `JpaPaymentRepositoryAdapter` | JPA Entity와 순수 Domain 객체 변환 |
| `LoggingPaymentAlertAdapter` | 운영 알림 포트의 기본 로그 구현 |

## 도메인 중심 아키텍처

아래 그림은 더 단순화한 구조입니다. 핵심은 Domain Core가 직접 Toss, PostgreSQL, 운영 알림 채널에 의존하지 않는다는 점입니다.

```mermaid
flowchart LR
    subgraph Domain["Domain Core"]
        Service["PaymentService"]
        Reconcile["ReconciliationWorker"]
        Cancel["CancellationWorker"]
        Webhook["WebhookSynchronizer"]
    end

    subgraph Ports["Ports"]
        GatewayPort["PaymentGatewayPort"]
        RepositoryPort["PaymentRepositoryPort"]
        AlertPort["PaymentAlertPort"]
    end

    subgraph Adapters["Adapters"]
        Toss["TossPgAdapter"]
        Jpa["JpaPaymentRepositoryAdapter"]
        Alert["LoggingPaymentAlertAdapter"]
    end

    subgraph External["External"]
        PG["Toss Payments"]
        DB["PostgreSQL"]
        Ops["Ops Alert"]
    end

    Domain --> Ports
    GatewayPort --> Toss --> PG
    RepositoryPort --> Jpa --> DB
    AlertPort --> Alert --> Ops
```

이 구조 덕분에 결제 승인, 보정 worker, 망취소 worker 테스트에서는 실제 DB나 실제 PG 없이 Fake Port를 주입해 상태 변화를 빠르게 검증할 수 있습니다.

## 핵심 결제 데이터 플로우

결제 승인 플로우에서 가장 중요한 원칙은 외부 PG 호출을 DB 트랜잭션 안에서 수행하지 않는 것입니다.

```mermaid
flowchart TD
    A["1. 결제 요청 수신"] --> B["2. 짧은 DB 트랜잭션<br/>PENDING 결제 생성"]

    B --> C["3. DB 트랜잭션 종료"]
    C --> D["4. 외부 PG 승인 API 호출<br/>No Transaction"]

    D -->|승인 성공| E["5-1. 짧은 DB 트랜잭션<br/>PENDING -> SUCCESS"]
    D -->|승인 실패| F["5-2. 짧은 DB 트랜잭션<br/>PENDING -> FAILED"]
    D -->|타임아웃| G["5-3. PENDING 유지<br/>즉시 실패 처리 금지"]

    G --> H["6. ReconciliationWorker가 나중에 PG 단건 조회"]
    H -->|PG 성공 확인| I["PROCESSING -> SUCCESS"]
    H -->|PG 실패 확인| J["PROCESSING -> FAILED"]
    H -->|PG 404| K["즉시 실패 금지<br/>pg_query_count 증가"]
    H -->|반복 실패| L["MANUAL_INTERVENTION<br/>운영자 개입"]

    I --> M["결제 정합성 확정"]
    J --> M
    K --> H
    L --> M
```

### 왜 이렇게 구현했는가

외부 PG API 호출은 네트워크 지연, timeout, 5xx 장애가 발생할 수 있습니다. 이 호출을 DB 트랜잭션 안에서 수행하면 PG 응답을 기다리는 동안 DB 커넥션을 계속 점유합니다. 트래픽이 늘거나 PG 장애가 발생하면 애플리케이션의 DB 커넥션 풀이 고갈될 수 있습니다.

이를 막기 위해 결제 승인 흐름을 세 단계로 나눴습니다.

1. 짧은 트랜잭션으로 `PENDING` 결제를 생성한다.
2. 트랜잭션이 없는 상태에서 PG 승인 API를 호출한다.
3. 다시 짧은 트랜잭션으로 PG 결과를 반영한다.

이 구조는 코드에서 다음 책임으로 분리되어 있습니다.

| 컴포넌트 | 책임 |
|---|---|
| `PaymentTransactionCreator` | `PENDING` 결제 생성, 중복 결제 차단 |
| `PaymentService` | 결제 승인 흐름 조율 |
| `PaymentGatewayPort` | 외부 PG 승인 호출 |
| `PaymentResultApplier` | PG 승인 결과를 조건부 업데이트로 반영 |

## 상태 머신 설계

결제 상태는 단순히 성공/실패만 존재하지 않습니다. 외부 PG와 내부 DB 사이에는 언제든 불확실한 상태가 생길 수 있습니다.

| 상태 | 의미 |
|---|---|
| `PENDING` | 결제 요청은 생성됐지만 최종 정합성이 아직 확정되지 않음 |
| `PROCESSING` | 보정 worker가 선점해 PG 상태를 확인 중 |
| `SUCCESS` | 결제 성공 확정 |
| `FAILED` | 결제 실패 확정 |
| `CANCEL_PENDING` | 돈은 움직였을 수 있으나 망취소가 실패해 취소 재시도가 필요함 |
| `CANCELED` | 취소 완료 |
| `MANUAL_INTERVENTION` | 자동 보정 한계를 넘어 운영자 확인 필요 |
| `MANUAL_REFUND_REQUIRED` | 자동 취소 한계를 넘어 수동 환불 필요 |

### 상태를 세분화한 이유

결제 도메인에서 가장 위험한 선택은 애매한 상태를 성급하게 실패로 확정하는 것입니다.

예를 들어 PG 승인 API가 timeout 났다고 해서 결제가 실패했다고 단정하면 안 됩니다. 실제로는 PG에서 결제가 성공했는데 우리 서버가 응답만 받지 못했을 수 있습니다. 이때 내부 상태를 `FAILED`로 바꾸면 고객은 실패 화면을 봤지만 돈은 빠져나간 상태가 됩니다.

그래서 timeout은 `PENDING`으로 남기고, 보정 worker가 나중에 PG 단건 조회로 정합성을 회복합니다.

## 주요 장애 시나리오와 방어 전략

### 1. 중복 결제

동일 유저가 동일 장바구니로 결제를 여러 번 시도할 수 있습니다. 이를 막기 위해 active 상태를 정의하고, 애플리케이션 조회와 DB partial unique index를 함께 사용했습니다.

Active 상태:

- `PENDING`
- `PROCESSING`
- `CANCEL_PENDING`
- `MANUAL_INTERVENTION`
- `MANUAL_REFUND_REQUIRED`

방어 전략:

- 결제 생성 전 `user_id + cart_id` 기준 active 결제 조회
- DB partial unique index로 TOCTOU race 2차 방어
- `saveAndFlush`로 충돌을 조기에 감지
- `DataIntegrityViolationException`을 도메인 충돌 결과로 변환

### 2. PG 승인 timeout

PG 승인 API timeout은 실패가 아니라 미확정 상태로 봅니다.

방어 전략:

- 승인 API는 자동 재시도하지 않음
- 내부 상태는 `PENDING` 유지
- 사용자에게는 재시도/처리중 응답 반환
- `ReconciliationWorker`가 나중에 PG 단건 조회로 상태 확인

### 3. PG 단건 조회 404

PG 단건 조회에서 404가 발생해도 즉시 실패 처리하지 않습니다. PG 내부 복제 지연이나 큐잉 지연 때문에 실제 결제는 존재하지만 조회 시점에 보이지 않을 수 있기 때문입니다.

방어 전략:

- 404를 `PgQueryResult.NotFound`로 분리
- `pg_query_count`만 증가
- `retry_count`와 의미를 분리
- 5회 이상 반복되면 `MANUAL_INTERVENTION`으로 격리

### 4. Webhook Race Condition

PG 승인 API 응답보다 웹훅이 먼저 도착할 수 있습니다.

방어 전략:

- 결과 반영 시 `WHERE status = 'PENDING'` 조건 사용
- `rows_affected == 0`이면 현재 상태 재조회
- 이미 `SUCCESS`면 성공 응답
- 이미 `FAILED`면 실패 응답
- 웹훅은 `PENDING`과 `PROCESSING`에서만 상태 반영 허용
- 동일 terminal 상태에 대한 중복 웹훅은 멱등 처리

### 5. 망취소 실패

비즈니스 룰상 취소가 필요하지만 PG 취소 API가 실패할 수 있습니다. 이 상태를 일반 실패와 섞으면 운영 추적이 어려워집니다.

방어 전략:

- 취소 실패 건을 `CANCEL_PENDING`으로 격리
- `CancellationWorker`가 별도 재시도
- 실패 시 `cancel_retry_count`만 증가
- 5회 이상 실패하면 `MANUAL_REFUND_REQUIRED`
- 운영 알림 포트 호출

## 카운터 설계

카운터는 장애 원인을 추적하기 위해 의미를 분리했습니다.

| 카운터 | 의미 | 임계치 도달 시 |
|---|---|---|
| `retry_count` | 보정 worker가 선점한 횟수 | `MANUAL_INTERVENTION` |
| `pg_query_count` | PG 단건 조회에서 404를 받은 횟수 | `MANUAL_INTERVENTION` |
| `cancel_retry_count` | PG 취소 API 실패 횟수 | `MANUAL_REFUND_REQUIRED` |

세 카운터를 분리한 이유는 장애 원인이 다르기 때문입니다.

- `retry_count`가 높으면 worker 처리 자체가 반복 실패한 것입니다.
- `pg_query_count`가 높으면 PG 조회에서 404가 반복된 것입니다.
- `cancel_retry_count`가 높으면 망취소 API가 반복 실패한 것입니다.

이를 하나의 retry count로 합치면 운영자가 어떤 문제를 봐야 하는지 알 수 없습니다.

## Resilience4j 정책

PG API라고 해서 모두 같은 재시도 정책을 적용하지 않았습니다.

| API | 정책 | 이유 |
|---|---|---|
| 승인 API | Circuit Breaker만 적용, retry 없음 | 결제 승인 재시도는 이중 승인 위험이 있음 |
| 조회 API | Retry + Circuit Breaker | 돈을 새로 움직이지 않는 조회이므로 제한적 재시도 가능 |
| 취소 API | Retry + Circuit Breaker | 망취소 성공률을 높이되, 실패 카운터와 수동 환불 상태로 격리 |

## Webhook 보안

웹훅 엔드포인트는 외부에서 호출되는 경계이기 때문에 반드시 검증이 필요합니다.

적용한 방어:

- raw payload와 `X-PG-Timestamp` 기반 HMAC-SHA256 서명 검증
- constant-time signature 비교
- timestamp 기반 replay attack 방어
- replay 허용 시간은 `payment.webhook.security.allowed-clock-skew-seconds` 설정으로 외부화
- signature 원문 로그 금지
- 알 수 없는 webhook status는 `400 Bad Request`

## Secure Coding Baseline

결제 서버에서는 정합성뿐 아니라 코드 레벨에서 확인 가능한 보안 기본기도 중요하다고 판단했습니다.

적용한 보안 기준은 다음과 같습니다.

- PG API key는 `application.yml`에 하드코딩하지 않고 `PG_API_KEY` 환경변수로만 주입
- 테스트 환경은 `application-test.yml`의 테스트 전용 key로 분리
- PG secret key는 `PgApiProperties`에서 blank 여부를 검증한 뒤 adapter와 webhook validator에 주입
- Webhook replay 허용 시간은 설정값으로 분리하고 양수 검증
- 결제 승인 요청 DTO는 `@Positive`로 `userId`, `cartId` 검증
- Webhook payload는 `@NotBlank`로 `orderId`, `status` 검증
- 잘못된 webhook payload는 도메인 로직으로 넘기지 않고 controller boundary에서 `400 Bad Request` 처리

## 테스트 전략

핵심 도메인 테스트는 classicist 스타일로 구성했습니다.

MockK나 Mockito로 내부 메서드 호출을 검증하기보다는, Fake Repository와 Fake Gateway를 직접 구현하고 실제 도메인 객체를 조립해 실행 후 상태 변화를 검증했습니다.

### 도메인 테스트

| 테스트 | 검증 내용 |
|---|---|
| `PaymentAuthorizationUnitTest` | 중복 결제 차단, PG 승인 성공/실패/timeout, 웹훅 race |
| `ReconciliationWorkerUnitTest` | timeout 복구, fake 404, poison pill, 조건부 업데이트 race |
| `CancellationWorkerUnitTest` | 망취소 성공/실패, 수동 환불 격상, race 방어 |
| `WebhookStatusSynchronizerTest` | 웹훅 상태 반영 범위와 멱등성 |
| `PaymentTransactionDomainTest` | 상태 전이와 카운터 임계치 |

### Adapter 테스트

`TossPgAdapterResilienceTest`는 `@RestClientTest`와 `MockRestServiceServer`로 분리했습니다.

도메인 테스트는 Fake 기반 상태 검증으로 빠르게 돌리고, 외부 HTTP 경계는 slice test로 요청 URL, 응답 매핑, retry 정책을 검증했습니다.

### 통합 테스트

Spring Context와 Testcontainers 기반 통합 테스트는 별도로 분리했습니다. Docker가 없는 환경에서는 skip되도록 구성해 로컬 테스트 안정성을 유지했습니다.

## 구현하면서 중요하게 본 기준

### 1. 실패를 빨리 확정하지 않는다

결제에서 timeout, 404, race는 실패가 아닐 수 있습니다. 그래서 애매한 상태를 `FAILED`로 덮지 않고 `PENDING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION` 같은 상태로 보존했습니다.

### 2. 외부 I/O와 DB 트랜잭션을 분리한다

PG 호출 중 DB 커넥션을 잡지 않도록 트랜잭션 경계를 짧게 나눴습니다. 이는 장애 전파를 막기 위한 인프라 보호 전략입니다.

### 3. 상태 업데이트는 조건부로 수행한다

웹훅, worker, API 응답이 동시에 같은 결제 건을 처리할 수 있으므로 `WHERE status = expectedStatus` 조건으로 최신 상태를 덮어쓰지 않게 했습니다.

### 4. 운영자가 볼 수 있는 상태를 만든다

자동화가 실패한 결제는 로그와 알림 포트로 추적 가능해야 합니다. 그래서 수동 개입 상태와 알림 포트를 별도로 설계했습니다.

### 5. 테스트는 상태 중심으로 검증한다

핵심 도메인에서는 “어떤 메서드가 몇 번 호출됐는가”보다 “결제 상태와 카운터가 어떻게 바뀌었는가”를 검증했습니다.
