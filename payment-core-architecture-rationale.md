# Architecture Rationale: Payment Core Edge Cases & Defense Strategies

본 문서는 결제 시스템 구축 시 발생할 수 있는 분산 환경의 치명적 결함(Edge Cases)을 식별하고,
시스템 가용성 및 데이터 정합성을 보호하기 위해 도입한 아키텍처 설계 근거(Rationale)를 명세합니다.

---

## 상태 전이 다이어그램 (State Machine)

```mermaid
stateDiagram-v2
    [*] --> PENDING : 결제 요청 인입 (기능 A, TX 1)
    PENDING --> PROCESSING : 워커 선점 (기능 B, TX 3)
    PROCESSING --> PENDING : 워커 크래시 후 10분 경과 (자가 치유)
    PROCESSING --> SUCCESS : PG SUCCESS 확인 (기능 B, TX 4)
    PROCESSING --> FAILED : PG FAILED 또는 404 최종 확인 (기능 B, TX 4)
    PROCESSING --> CANCEL_PENDING : 망취소 API 실패 (기능 B, TX 4)
    PROCESSING --> MANUAL_INTERVENTION : retry_count >= 5 (Poison Pill)
    CANCEL_PENDING --> CANCELED : 취소 성공 (기능 C, TX 7)
    CANCEL_PENDING --> MANUAL_REFUND_REQUIRED : cancel_retry_count >= 5 (기능 C, TX 7)
    PENDING --> SUCCESS : 웹훅 선처리 (Webhook Race)
    PENDING --> FAILED : 웹훅 선처리 (Webhook Race)
    PROCESSING --> SUCCESS : 웹훅 처리 (Worker Race)
    PROCESSING --> FAILED : 웹훅 처리 (Worker Race)
```

---

## ⚙️ 핵심 비즈니스 로직 및 트랜잭션(TX) 경계

본 시스템은 외부 네트워크(PG사) 지연이 내부 DB 커넥션 풀 고갈로 이어지는 것을 막기 위해, 트랜잭션을 극단적으로 분리(Decoupling)하여 설계되었습니다.

### [기능 A] 결제 승인 (Payment Authorization)
*목표: 외부 통신 시 DB 리소스 점유 해제 및 이중 결제 차단*

1. **요청 인입 및 세팅 [No TX Area]**
   - MDC `Trace-ID` 발급 및 고유 식별자(`order_id`) 채번 (TSID/UUIDv4).
2. **세션 락 및 결제 상태 초기화 [TX 1 시작]**
   - 신규 `order_id`를 `status = 'PENDING'`으로 DB에 Insert.
   - *(Hole 1 방어)* DB 레벨 Partial Unique Index 제약에 의해 동시 요청 시 예외 발생.
   - **[TX 1 종료]** DB 커넥션 즉시 반납.
3. **외부 PG사 승인 API 호출 [No TX Area]**
   - DB 커넥션이 없는 상태로 PG사 승인 API 호출. 
   - 타임아웃(3초) 발생 시 절대 재시도하지 않고 로직 종료 (이후 워커로 위임).
   - 테스트에서 PG 승인 호출 시점에 활성 트랜잭션이 없음을 검증.
4. **결과 수신 및 최종 상태 반영 [TX 2 시작]**
   - PG사 응답(SUCCESS/FAILED)에 따라 `UPDATE ... WHERE status = 'PENDING'`.
   - *(Hole 6 방어)* `rows_affected == 0`일 경우 현재 상태를 재조회하여 웹훅 선처리 여부 확인 후 응답 분기.
   - **[TX 2 종료]**

### [기능 B] 결제망 보정 워커 (Reconciliation Worker)
*목표: 좀비 데이터(서버 다운, 타임아웃)의 자가 치유 및 정합성 보장*

1. **생명주기 검증 [No TX Area]**
   - 1분 주기 기동. `SIGTERM` 수신 시 스케줄러 즉각 중단 (Graceful Shutdown).
2. **처리 대상 선점 및 낙관적 잠금 해제 [TX 3 시작]**
   - *(Hole 4 방어)* `(PENDING > 3m) OR (PROCESSING > 10m)` 조건으로 데이터 100건 타겟팅.
   - `SKIP LOCKED`로 락 경합 없이 선점. `status = 'PROCESSING'`, `retry_count++`로 Update.
   - `retry_count >= 5`인 Poison Pill 건은 `MANUAL_INTERVENTION` 처리 후 제외.
   - **[TX 3 종료]** 외부 통신 전 DB 락 전면 해제.
3. **PG사 상태 동기화 [No TX Area]**
   - 코틀린 코루틴(Coroutines) 활용, 비동기 병렬로 PG사 단건 조회.
   - 테스트에서 PG 단건 조회 호출 시점에 활성 트랜잭션이 없음을 검증.
4. **결과 동기화 및 보상 트랜잭션 [TX 4 / TX 5 시작]**
   - *(Hole 3 방어)* PG 응답 404 시: `pg_query_count++` 후 `PENDING` 유지 (임계치 도달 시 수동 개입 처리).
   - PG 응답 SUCCESS/FAILED 시: `WHERE status = 'PROCESSING'` 조건으로만 해당 상태를 DB Update.
   - *(Hole 5 방어)* 비즈니스 룰상 망취소가 필요한데 취소 API가 실패할 경우: 상태를 `CANCEL_PENDING`으로 격리 (기능 C로 위임).
   - **[TX 종료]**

### [기능 C] 취소 전용 재시도 워커 (Cancellation Worker)
*목표: 환불 실패(망취소) 건에 대한 안전한 격리와 끈질긴 재시도*

1. **취소 대상 선점 [TX 6 시작]**
   - `CANCEL_PENDING` 상태 데이터 `LIMIT 50` 선점. 이 단계에서는 아직 실패가 확정되지 않았으므로 `cancel_retry_count`를 증가시키지 않음.
   - **[TX 6 종료]**
2. **망취소 API 재시도 [No TX Area]**
   - 지수적 백오프(Exponential Backoff) 적용 PG사 취소 재호출.
   - 테스트에서 PG 취소 호출 시점에 활성 트랜잭션이 없음을 검증.
3. **최종 결과 처리 [TX 7 시작]**
   - 성공 시 `WHERE status = 'CANCEL_PENDING'` 조건으로 `CANCELED` Update.
   - 취소 API 실패 시 `WHERE status = 'CANCEL_PENDING'` 조건으로 `cancel_retry_count++`.
   - 취소 API 누적 5회 실패 시 `MANUAL_REFUND_REQUIRED`로 격상 및 `PaymentAlertPort` 호출.
   - **[TX 7 종료]**

---

## 🚨 [Hole 1] 이중 결제 (Double Payment)

### 1. 식별된 구멍 (The Hole)
사용자가 결제 처리 중 지연을 참지 못하고 '새로고침'을 누르거나, 뒤로 가기 후 재결제를 시도하는 경우.

### 2. 치명적 문제 (The Problem)
동일한 장바구니(Cart) 요청에 대해 완전히 새로운 `order_id`가 발급되어 PG사로 다중 요청이 전송됨.
결과적으로 고객의 계좌에서 돈이 두 번 빠져나가는 CS 대참사 발생.

### 3. 방어 아키텍처 (The Solution)

**[1차 방어] 애플리케이션 레벨 Active Order Lock**
결제 트랜잭션 진입 시, `user_id + cart_id` 기반으로 아직 결제 정합성이 확정되지 않은
상태(`PENDING`, `PROCESSING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED`)의 거래가
존재하는지 선행 조회. 진행 중인 거래가 단 1건이라도 존재할 경우, 신규 `order_id` 발급 자체를
차단하고 `ConflictException`을 던져 원천적으로 이중 결제를 방어.

**[2차 방어] DB 레벨 유니크 제약 (TOCTOU Race Condition 방어)**

> **설계 의도:** 동시 요청 2개가 나노초 차이로 SELECT를 실행하면 둘 다 0건을 읽고
> 둘 다 INSERT를 시도하는 TOCTOU(Time-of-check to Time-of-use) 경합이 발생한다.
> 애플리케이션 레벨 락만으로는 이 케이스를 막을 수 없으며, DB 유니크 제약을 통한
> 2차 방어선이 반드시 필요하다.

```sql
-- 부분 유니크 인덱스: Active 상태인 건에 한해 (user_id, cart_id) 중복 차단
CREATE UNIQUE INDEX uix_active_order
ON payment_transactions(user_id, cart_id)
WHERE status IN (
    'PENDING',
    'PROCESSING',
    'CANCEL_PENDING',
    'MANUAL_INTERVENTION',
    'MANUAL_REFUND_REQUIRED'
);
```

두 번째 INSERT는 DB에서 `UniqueConstraintViolation`으로 자동 거부되며,
애플리케이션에서 이 예외를 잡아 `ConflictException`으로 변환하여 유저에게 반환한다.

---

## 🚨 [Hole 2] PG 승인 직후 서버 다운 (The Blind Crash)

### 1. 식별된 구멍 (The Hole)
결제 승인 API(기능 A)에서 PG사로 결제 요청을 보내고 `SUCCESS` 응답을 받았으나,
DB에 상태를 `SUCCESS`로 업데이트하기 직전 OOM이나 K8s 롤링 배포로 인해 인스턴스가 다운되는 경우.

### 2. 치명적 문제 (The Problem)
PG사에서는 이미 고객 돈을 차감했으나, 내부 DB에는 `PENDING` 상태로 영구 정지됨.
클라이언트(유저)는 타임아웃 에러를 보게 됨.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** 외부 PG 호출과 DB 업데이트는 하나의 트랜잭션으로 묶을 수 없다.
> 외부 네트워크 I/O 중 DB 커넥션을 점유하면 커넥션 풀 고갈로 전체 서비스가 다운되기 때문이다.
> 이 구조적 한계를 인정하고, 엇갈린 상태를 사후에 보정하는 Eventual Consistency 전략을 채택한다.

**결제망 보정 워커(Reconciliation Worker) 도입:** 3분 이상 `PENDING` 상태인 데이터를 긁어모아
PG사 단건 조회를 통해 상태를 동기화하는 비동기 워커 설계. 서버가 죽어서 엇갈린 데이터라도,
워커가 PG사에서 `SUCCESS`를 확인한 뒤 DB를 최종 업데이트하여 정합성을 복원한다.

---

## 🚨 [Hole 3] 가짜 404 응답의 함정 (The Fake 404 Trap)

### 1. 식별된 구멍 (The Hole)
워커가 상태 보정을 위해 PG사에 단건 조회를 했을 때 `404 Not Found`가 반환되는 경우.

### 2. 치명적 문제 (The Problem)
단순히 "요청이 PG사에 안 갔다"고 단정 짓고 즉시 `FAILED` 처리할 경우 대형 사고 유발.
PG사 내부의 복제 지연(Replication Lag)이나 큐잉 지연으로 인해 실제로는 결제가 진행 중인데
찰나의 시간 차로 404가 뜰 수 있음. 돈이 빠져나갔음에도 `FAILED` 처리해 버리는 치명적 정합성 훼손 발생.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** 404는 "없다"가 아니라 "지금 이 순간 확인할 수 없다"로 해석해야 한다.
> 확정적 실패는 PG사가 "해당 거래가 존재하지 않음"을 명시적으로 내려줄 때만이며,
> 이는 단순 404와 PG사 스펙 상 구분되는 별도 응답 코드로 확인해야 한다.
> `pg_query_count`를 `retry_count`와 분리하는 이유는 아래 Hole 3-1을 참조.

**404 응답의 미확정 취급:** 404 응답을 즉각적인 실패로 간주하지 않고 `pg_query_count`를
활용해 재시도 대상으로 편입. 5회 이상 반복 확인 후에도 404일 때만 `MANUAL_INTERVENTION`으로
전환하여 `PaymentAlertPort`를 호출.

**Toss 응답 매핑 정책:** PG 어댑터는 HTTP 200 응답을 무조건 성공으로 보지 않습니다.
`status = DONE`일 때만 성공으로 매핑하고, `ABORTED`, `EXPIRED`, `CANCELED` 등 명시적 실패/취소
상태는 도메인 실패 결과로 변환합니다. HTTP 404는 `NotFound`로 분리하여 가짜 404 방어 로직이
작동하도록 하며, 네트워크 타임아웃은 별도 timeout/error 결과로 격리합니다.

---

## 🚨 [Hole 3-1] retry_count 이중 용도 충돌 (Counter Semantic Collision)

### 1. 식별된 구멍 (The Hole)
`retry_count` 단일 카운터가 두 가지 의미로 혼용되는 경우.
- Poison Pill 판단 기준: "이 건이 몇 번이나 워커에게 선점됐는가" (`retry_count >= 5`)
- 가짜 404 재시도 기준: "PG사에 단건 조회를 몇 번 시도했는가"

### 2. 치명적 문제 (The Problem)
404가 3번 떠서 `retry_count`가 3이 된 건이, 다음 워커 사이클에서 2번만 더 선점되면
Poison Pill(`retry_count >= 5`)로 분류되어 `MANUAL_INTERVENTION`으로 격리됨.
"404가 많이 왔다"는 이유와 "처리 자체가 안 되는 좀비"라는 이유가 뒤섞여
운영팀이 원인을 추적할 수 없게 됨.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** 카운터의 의미(Semantic)는 하나여야 한다. 복합 의미를 가진 카운터는
> 장애 상황에서 원인 분석을 불가능하게 만들고, 잘못된 자동화 분기를 유발한다.

**카운터 역할 분리:**

| 컬럼명 | 의미 | Poison Pill 기준 |
|---|---|---|
| `retry_count` | 워커가 이 건을 선점한 총 횟수 | `>= 5` → `MANUAL_INTERVENTION` |
| `pg_query_count` | PG 단건 조회에서 404를 받은 횟수 | `>= 5` → `MANUAL_INTERVENTION` (404 누적) |
| `cancel_retry_count` | 취소 API 호출 실패 횟수 | `>= 5` → `MANUAL_REFUND_REQUIRED` |

각 카운터가 독립적으로 증가하여, 장애 원인을 컬럼만 보고도 즉시 파악할 수 있도록 설계.

---

## 🚨 [Hole 4] PROCESSING 상태의 영구 잠김 (Zombie Processing)

### 1. 식별된 구멍 (The Hole)
워커가 DB에서 100건의 `PENDING` 데이터를 `PROCESSING`으로 선점한 직후,
PG사와 통신하기 전 워커 인스턴스 자체가 크래시되는 경우.

### 2. 치명적 문제 (The Problem)
해당 100건이 `PROCESSING` 상태에 머물러 있기 때문에, 다음 워커 사이클의
타겟팅 쿼리(`WHERE status = 'PENDING'`)에 영원히 잡히지 않고 좀비 데이터로 남게 됨.
`retry_count`도 증가하지 않아 Poison Pill로도 분류되지 않는 완전한 사각지대.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** 워커가 죽으면 선점한 데이터도 함께 묻힌다. 이를 막기 위해
> `updated_at` 타임스탬프를 시간적 TTL(Time-To-Live)로 활용하여 잠긴 건을
> 다른 워커가 자동으로 재선점할 수 있도록 자가 치유(Self-healing) 구조를 설계한다.

**낙관적 상태 잠금 해제 쿼리 도입:**

```sql
SELECT * FROM payment_transactions
WHERE
  (status = 'PENDING'     AND created_at  < NOW() - INTERVAL '3 minutes')
  OR
  (status = 'PROCESSING'  AND updated_at  < NOW() - INTERVAL '10 minutes')
ORDER BY created_at ASC
LIMIT 100
FOR UPDATE SKIP LOCKED;
```

10분 이상 `PROCESSING`인 건은 워커 다운으로 간주하여, 다른 워커가 안전하게
재선점(`SKIP LOCKED`)하도록 자가 치유(Self-healing) 로직 구현.

---

## 🚨 [Hole 5] 망취소 API 실패 (The Failed Refund)

### 1. 식별된 구멍 (The Hole)
결제는 `SUCCESS`로 처리되었으나 비즈니스 룰(재고 소진, 한도 초과 등)에 의해
즉시 결제 취소(Refund) API를 호출했는데, PG사 타임아웃 등의 네트워크 에러로 취소가 실패하는 경우.

### 2. 치명적 문제 (The Problem)
유저의 돈은 결제되었고 취소는 안 되었는데, 트랜잭션이 끊어지면서 후속 처리가 사라짐.
'가장 위험한 돈이 걸린 문제'가 방치됨.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** 망취소 실패는 일반 재시도 로직으로 처리하면 안 된다.
> 이 케이스는 "돈이 빠져나갔으나 취소가 안 된 상태"이며, 워커의 일반 retry_count와
> 생명주기를 공유하면 다른 실패 케이스와 뒤섞여 추적이 불가능해진다.
> 반드시 전용 상태와 전용 파이프라인으로 격리해야 한다.

**상태 격리 및 전용 파이프라인 구축:**
즉각 실패 시 DB 상태를 `CANCEL_PENDING`으로 격리.

**취소 전용 보정 워커(Cancellation Worker) 신설:**
망취소 실패 건만 별도로 타겟팅하여 PG사 상태가 정상 취소될 때까지 지수적 백오프로 재시도.
최종 실패 시 `MANUAL_REFUND_REQUIRED`로 격상하여 재무팀/운영팀이 수동 환불하도록 강제 시스템화.

---

## 🚨 [Hole 6] 웹훅 선처리 충돌 (Webhook Race Condition)

### 1. 식별된 구멍 (The Hole)
결제 승인 API가 PG사 응답을 받아 `UPDATE status = 'SUCCESS'`를 실행하려는데,
PG사의 웹훅(Webhook)이 우리 서버에 1밀리초 더 일찍 도착해 DB를 이미 변경한 경우.

### 2. 치명적 문제 (The Problem)
`UPDATE ... WHERE status = 'PENDING'` 조건에 의해 `0 rows affected`가 반환됨.
이를 단순 예외(Exception)로 처리하면 결제가 성공했음에도 유저에게는 '결제 실패' 오류 화면이 노출됨.

또한 PG사 정책에 따라 웹훅이 `SUCCESS`가 아닌 `FAILED`를 먼저 쓰는 케이스도 존재하며,
이 경우 분기 처리가 다르게 동작해야 한다.

### 3. 방어 아키텍처 (The Solution)

> **설계 의도:** `0 rows affected`는 에러가 아니라 "이미 누군가 처리했다"는 신호다.
> 이 신호를 받았을 때 현재 상태를 재조회하여, 그 상태에 맞는 응답을 내려주는 것이
> 멱등성(Idempotency)을 보장하는 올바른 설계다.
> 웹훅이 FAILED를 먼저 쓰는 케이스는 PG사 스펙에서 발생 가능 여부를 사전에 확인하고,
> 가능하다면 아래 분기를 반드시 명시해야 한다.

**0 rows affected 엣지 케이스 전체 분기 처리:**

```
UPDATE rows_affected == 0
  └─ SELECT 현재 status 재조회
       ├─ SUCCESS  → 웹훅이 선처리. 결제 성공 응답 반환 ✅
       ├─ FAILED   → 웹훅이 FAILED 선처리 (PG 스펙 확인 필요). 결제 실패 응답 반환
       └─ 그 외    → 예상치 못한 상태. 500 에러 및 알림 포트 호출
```

**웹훅 엔드포인트 보안 정책:**

- `X-PG-Timestamp`와 raw body를 함께 HMAC-SHA256으로 서명한 값을 `X-PG-Signature`로 검증한다.
- signature 비교는 constant-time 방식으로 수행하여 timing attack 가능성을 줄인다.
- timestamp가 허용 범위를 벗어난 요청은 replay attack으로 보고 거절한다.
- signature 원문은 로그에 남기지 않는다.
- 웹훅 상태 반영은 `PENDING`과 `PROCESSING`에서만 허용한다. 워커가 선점한 직후 정상 웹훅이 도착할 수 있기 때문이다.
- 알 수 없는 웹훅 status는 조용히 무시하지 않고 `400 Bad Request`로 거절한다.

---

## 🛠️ 비기능적 방어 및 인프라 안정성 전략 (System Resilience)

본 시스템은 코드 레벨의 정합성 방어를 넘어, 인프라의 가변성과 장애 확산을 차단하기 위한 비기능적 요구사항을 설계에 포함합니다.

### 1. 회복 탄력성 및 외부 장애 격리 (Fault Tolerance)
외부 PG사의 지연이나 장애가 내부 시스템의 연쇄 중단(Cascading Failure)으로 번지지 않도록 **Resilience4j**를 활용한 격리 전략을 채택합니다.

* **Approval Circuit Breaker without Retry:** [기능 A]의 PG 승인 API는 자동 재시도하지 않습니다. 승인 요청은 고객 결제와 직접 연결되므로, 타임아웃이나 5xx가 발생하면 내부 상태를 `PENDING`으로 유지하고 보정 워커가 PG 단건 조회로 정합성을 복구합니다. Circuit Breaker는 적용하되 retry는 적용하지 않아 이중 승인 가능성을 차단합니다.
* **Query Retry:** [기능 B]의 PG 단건 조회는 돈을 새로 움직이지 않는 보정 작업이므로 제한된 재시도를 허용합니다.
* **Exponential Backoff Retry:** [기능 C]의 망취소 로직에서 단순 재시도가 아닌, 지수적 백오프 전략을 적용하여 외부 시스템에 가해지는 부하를 조절하고 성공 확률을 높입니다.
* **Infra-aware Configuration:** `application.yml`의 모든 타임아웃(Read/Connect)과 커넥션 풀(HikariCP) 설정은 환경 변수(ENV)로 관리합니다. 이는 K8s 환경에서 트래픽 변화에 따라 코드 수정 없이 즉각적인 인프라 튜닝이 가능한 **Stateless 아키텍처**를 지향하기 위함입니다.

### 2. 시스템 생명주기 및 우아한 종료 (Graceful Shutdown)
결제와 같은 고정합 도메인에서는 인스턴스 종료 시 진행 중인 트랜잭션의 안전한 마무리가 필수적입니다.

* **Graceful Shutdown 활성화:** Spring Boot의 `server.shutdown=graceful` 설정을 통해 신규 요청은 차단하되, 이미 유입된 결제 요청은 최대 설정 시간(예: 30초) 동안 처리를 완료하고 종료됩니다.
* **워커 세이프티 (Worker Safety):** [기능 B, C]와 같은 백그라운드 워커는 `SmartLifecycle` 또는 `@PreDestroy`를 구현합니다. `SIGTERM` 신호 수신 시, 현재 선점하여 처리 중인 결제 건의 `UPDATE` 로직이 완료될 때까지 워커의 스레드 풀 종료를 지연시켜 데이터 정합성 유실을 방지합니다.

### 3. 운영 관측성과 수동 개입 (Observability & Manual Ops)

자동화가 한계에 도달한 결제 건은 운영자가 즉시 추적할 수 있어야 합니다.

* **Alert Port:** `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED` 전환 시 `PaymentAlertPort`를 통해 알림 경계를 호출합니다. 현재 구현은 로그 기반 어댑터이며, Slack/PagerDuty 등 외부 알림 채널은 이 포트의 구현체로 교체할 수 있습니다.
* **상태 전이 로그:** 상태 전이 로그에는 `orderId`, 이전 상태, 다음 상태, 전이 원인, `retry_count`, `pg_query_count`, `cancel_retry_count`를 남깁니다.
* **민감 정보 로깅 금지:** 카드번호, 고객 식별번호, PG secret key, webhook signature 원문은 로그에 남기지 않습니다.
* **운영 조회 후보:**
  - 장기 `PENDING`: `status = 'PENDING' AND created_at < NOW() - INTERVAL '3 minutes'`
  - 장기 `PROCESSING`: `status = 'PROCESSING' AND updated_at < NOW() - INTERVAL '10 minutes'`
  - 취소 대기: `status = 'CANCEL_PENDING'`
  - 수동 개입: `status IN ('MANUAL_INTERVENTION', 'MANUAL_REFUND_REQUIRED')`

---

## 📋 전체 방어 전략 요약

| # | Edge Case | 핵심 방어 전략 | 위험도 |
|---|---|---|---|
| 1 | 이중 결제 | 애플리케이션 락 + DB 유니크 제약 (2중 방어) | 🔴 매우 높음 |
| 2 | PG 승인 후 서버 다운 | Reconciliation Worker (Eventual Consistency) | 🔴 매우 높음 |
| 3 | 가짜 404 | 즉시 FAILED 금지, pg_query_count 기반 재시도 | 🔴 매우 높음 |
| 3-1 | retry_count 충돌 | 카운터 역할 분리 (3개 독립 컬럼) | 🟠 높음 |
| 4 | PROCESSING 영구 잠김 | updated_at TTL 기반 자가 치유 쿼리 | 🟠 높음 |
| 5 | 망취소 실패 | CANCEL_PENDING 격리 + 전용 워커 | 🔴 매우 높음 |
| 6 | 웹훅 Race Condition | 0 rows affected 재조회 + 전체 상태 분기 | 🟠 높음 |
