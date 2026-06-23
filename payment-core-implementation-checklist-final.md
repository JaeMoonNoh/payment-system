# 결제 코어 도메인 구현 체크리스트 (행위 중심 설계)

> **설계 철학**
> ERD와 컬럼은 비즈니스 행위를 먼저 정의하고 테스트로 검증한 뒤,
> "이 행위를 기억하려면 어떤 데이터가 필요한가"로부터 자연스럽게 도출된다.
> DB 스키마에 종속된 코드가 아닌, 행위가 스키마를 결정하는 구조를 지향한다.
> **파라미터 목록과 ERD는 이 문서의 맨 마지막 섹션에 결과물로 위치한다.**

- Webhook Signature 검증 — 이건 진짜 Must-Have
  - 이건 반박 여지가 없어요. 지금 설계에서 /webhook 엔드포인트가 열려있으면 누구나 POST 날려서 order_id랑 status=SUCCESS 담아 보내면 결제 성공 처리돼요. 이건 아키텍처 결함이 아니라 보안 구멍이에요. 가장 먼저 들어가야 해요.

---

## 1. [기능 A] 결제 승인 비즈니스 룰 (Payment Authorization)

### 행위 1-1. 중복 결제 원천 차단 (이중 결제 방지)

- [ ] **행위 정의:** 동일 유저가 동일 장바구니로 결제를 시도할 때, 진행 중인 건이 있으면 신규 결제를 차단한다.
- [ ] **Test:** 동일한 `user_id + cart_id`로 동시에 2건의 결제 요청 시, 1건만 진행되고 나머지는 `ConflictException`을 반환하는가?
- [ ] **구현**
  - [ ] 진입 시 `user_id + cart_id` 기준 Active 상태(`PENDING`, `PROCESSING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED`) 선행 조회 및 `ConflictException` 반환
  - [ ] `DataIntegrityViolationException` 발생 시 `ConflictException`으로 변환하는 Handler 구현
  - [ ] 💡 *[TOCTOU 방어]* 애플리케이션 레벨 조회만으로는 나노초 단위 동시 요청을 막을 수 없다. 행위 검증 완료 후, DB 레벨 2차 방어선 추가 (→ 섹션 5 인덱스 적용)
- [ ] **도출된 파라미터**
  - `user_id` — 어떤 유저의 결제인지 식별
  - `cart_id` — 어떤 장바구니에 대한 결제인지 식별
  - `status` — 결제가 현재 진행 중(`PENDING`)인지 판단하기 위한 상태값
  - `order_id` — 💡 Auto Increment는 분산 환경에서 예측 가능하고 삽입 순서에 의존해 충돌 위험이 있다. 애플리케이션 레벨에서 시간순 정렬이 가능한 고유 식별자(TSID/UUIDv4)를 직접 채번하여 DB 의존성을 제거한다.

---

### 행위 1-2. 외부 통신 중 DB 커넥션 비점유 (인프라 보호)

- [ ] **행위 정의:** PG사 API를 호출하는 시점에 DB 트랜잭션(커넥션)을 물고 있지 않아야 한다.
- [ ] **Test:** PG사 승인 API 호출 시점에 현재 스레드가 활성 트랜잭션을 보유하고 있지 않은가?
- [ ] **구현**
  - [ ] `PENDING` Insert 트랜잭션(TX 1)을 PG 호출 전에 명시적으로 종료
  - [ ] PG 호출 구간을 `@Transactional` 바깥에 배치하여 커넥션 풀 점유 없음을 보장
  - [ ] 💡 외부 네트워크 지연이 내부 커넥션 풀 고갈로 전파되는 것을 막기 위한 핵심 트랜잭션 경계 설계
- [ ] **도출된 파라미터**
  - 없음 (트랜잭션 경계 설계 문제이며, 새로운 상태값을 필요로 하지 않음)

---

### 행위 1-3. PG 응답 결과의 멱등적 반영 (Webhook Race Condition 방어)

- [ ] **행위 정의:** PG 응답을 받아 DB를 업데이트하려 할 때, 이미 웹훅이 선처리한 경우 에러 없이 현재 상태에 맞는 응답을 반환한다.
- [ ] **Test:** 웹훅이 1ms 먼저 `SUCCESS`로 상태를 변경한 상태에서 결제 승인 API가 `UPDATE`를 시도했을 때, 에러가 아닌 결제 성공 응답을 반환하는가?
- [ ] **구현**
  - [ ] `UPDATE ... WHERE status = 'PENDING'` 조건으로 상태 업데이트 (상태 머신 조건)
  - [ ] `rows_affected == 0` 시 현재 상태 재조회 후 분기 처리
    - `SUCCESS` → 결제 성공 응답 반환
    - `FAILED` → 결제 실패 응답 반환
    - 그 외 → 500 에러 및 알람 발생
  - [ ] 💡 `0 rows affected`는 에러가 아니라 "이미 누군가 처리했다"는 신호다. 이를 예외로 처리하면 결제 성공 건이 실패 화면으로 노출된다.
- [ ] **도출된 파라미터**
  - 없음 (기존 `status` 컬럼으로 충분히 분기 처리 가능)

---

## 2. [기능 B] 결제망 보정 비즈니스 룰 (Reconciliation Worker)

### 행위 2-1. 좀비 트랜잭션 자가 치유 (Self-healing)

- [ ] **행위 정의:** 일정 시간 이상 `PENDING`이 유지된 건을 감지하여 PG사와 상태를 동기화한다. 워커 크래시로 `PROCESSING`에 묶인 건도 다른 워커가 재선점할 수 있어야 한다.
- [ ] **Test 1:** 3분 이상 `PENDING`인 건을 워커가 정상적으로 선점하는가?
- [ ] **Test 2:** 워커가 죽어 10분 이상 `PROCESSING`에 묶인 건을 다른 워커가 재선점하는가?
- [ ] **구현**
  - [ ] 선점 쿼리 조건: `(status = 'PENDING' AND created_at < NOW() - 3m) OR (status = 'PROCESSING' AND updated_at < NOW() - 10m)`
  - [ ] `FOR UPDATE SKIP LOCKED`로 다중 워커 노드 간 중복 선점 방지
  - [ ] 선점 시 `status = 'PROCESSING'`, `updated_at = NOW()` Update
  - [ ] 💡 `SKIP LOCKED`는 `FOR UPDATE`와 달리 이미 잠긴 행을 대기하지 않고 건너뛴다. 워커 노드가 여러 개일 때 동일 건의 중복 처리를 DB 레벨에서 방지하는 핵심 구문.
- [ ] **도출된 파라미터**
  - `created_at` — PENDING 지속 시간 측정 (3분 초과 여부 판단)
  - `updated_at` — PROCESSING 잠금 지속 시간 측정 (10분 초과 여부 판단)

---

### 행위 2-2. 무한 루프 방지 (Poison Pill 격리)

- [ ] **행위 정의:** 원인 불명으로 계속 실패하는 건이 워커를 무한히 점유하지 않도록, 일정 횟수 이상 시도된 건은 수동 개입 상태로 격리한다.
- [ ] **Test:** 동일한 건이 5번 이상 워커에게 선점됐다 실패했을 때, 6번째 사이클에서 `MANUAL_INTERVENTION`으로 격리되고 슬랙 알람이 발생하는가?
- [ ] **구현**
  - [ ] 선점 시마다 `retry_count++`
  - [ ] `retry_count >= 5` 조건 충족 시 `MANUAL_INTERVENTION` 처리 및 슬랙 알람 발송
  - [ ] `MANUAL_INTERVENTION` 건은 이후 선점 쿼리 타겟에서 제외됨을 확인
- [ ] **도출된 파라미터**
  - `retry_count` — "워커가 이 건을 선점한 총 횟수"를 기억하기 위한 카운터

---

### 행위 2-3. 가짜 404 판별 (Replication Lag 방어)

- [ ] **행위 정의:** PG사 단건 조회에서 404가 반환되더라도 즉시 실패로 처리하지 않고, 일정 횟수까지 재시도 후 최종 판단한다.
- [ ] **Test 1:** PG사 단건 조회에서 404가 4번 연속 반환됐을 때, `FAILED`가 아닌 재시도 대기 상태를 유지하는가?
- [ ] **Test 2:** `pg_query_count >= 5` 도달 시 `MANUAL_INTERVENTION`으로 격리되고, `retry_count`는 변경되지 않는가? (카운터 독립성 검증)
- [ ] **구현**
  - [ ] 404 응답 시 `pg_query_count++` 후 `PENDING` 유지 (즉시 FAILED 금지)
  - [ ] `pg_query_count >= 5` 도달 시 `MANUAL_INTERVENTION` 처리 및 슬랙 알람 발송
  - [ ] 💡 `retry_count`와 `pg_query_count`를 혼용하면 "워커 선점 5회 실패"와 "PG 조회 5회 404"가 뒤섞여 장애 원인 추적이 불가능해진다. 반드시 분리.
- [ ] **도출된 파라미터**
  - `pg_query_count` — "PG사 단건 조회를 시도한 횟수"를 별도로 기억하기 위한 카운터

> **카운터 의미 정리 (도출 결과 요약)**
>
> | 컬럼명 | 의미 | 임계치 도달 시 |
> |---|---|---|
> | `retry_count` | 워커가 이 건을 선점한 총 횟수 | `>= 5` → `MANUAL_INTERVENTION` |
> | `pg_query_count` | PG 단건 조회 404 횟수 | `>= 5` → `MANUAL_INTERVENTION` |
> | `cancel_retry_count` | 망취소 API 실패 횟수 | `>= 5` → `MANUAL_REFUND_REQUIRED` |

---

### 행위 2-4. PG 응답별 상태 동기화 및 망취소 위임

- [ ] **행위 정의:** PG 단건 조회 결과에 따라 내부 상태를 정합성 있게 업데이트하고, 망취소가 필요한 경우 전용 워커로 위임한다.
- [ ] **Test 1:** PG 조회 결과가 `SUCCESS`일 때 내부 상태가 `SUCCESS`로 변경되는가?
- [ ] **Test 2:** 망취소 API 실패 시 해당 건이 `CANCEL_PENDING`으로 격리되어 기능 B 워커의 다음 사이클 타겟에서 제외되는가?
- [ ] **구현**
  - [ ] PG `SUCCESS` 응답 → `WHERE status = 'PROCESSING'` 조건으로 `SUCCESS` Update (웹훅 충돌 2차 방어)
  - [ ] PG `FAILED` 응답 → `FAILED` Update
  - [ ] 비즈니스 룰 취소 필요 시 → PG 망취소 API 호출
    - 취소 성공 → `CANCELED` Update
    - 취소 실패 → `CANCEL_PENDING` Update (기능 C로 위임)
  - [ ] 기능 B 선점 쿼리에서 `CANCEL_PENDING` 상태 제외 확인
- [ ] **도출된 파라미터**
  - `CANCEL_PENDING` — "돈이 빠져나갔으나 취소가 실패한 건"을 일반 건과 구분하기 위한 격리 상태값

---

## 3. [기능 C] 망취소 전용 비즈니스 룰 (Cancellation Worker)

### 행위 3-1. 취소 실패 건의 집요한 재시도 및 최종 에스컬레이션

- [ ] **행위 정의:** 격리된 `CANCEL_PENDING` 건을 지수적 백오프로 재시도하고, 최종 실패 시 수동 환불 프로세스로 강제 에스컬레이션한다.
- [ ] **Test 1:** `CANCEL_PENDING` 건에 대해 Exponential Backoff를 적용하여 망취소 API를 재시도하는가?
- [ ] **Test 2:** `cancel_retry_count >= 5` 도달 시 `MANUAL_REFUND_REQUIRED`로 변경되고 슬랙 알람이 발생하는가?
- [ ] **Test 3:** `cancel_retry_count` 증가가 기능 B의 `retry_count`에 영향을 주지 않는가? (카운터 독립성 검증)
- [ ] **구현**
  - [ ] `CANCEL_PENDING` 대상 선점
  - [ ] Resilience4j Exponential Backoff 기반 망취소 API 재호출
  - [ ] 취소 성공 시 `status = 'CANCELED'`
  - [ ] 취소 실패 시 `cancel_retry_count++`
  - [ ] `cancel_retry_count >= 5` 도달 시 `MANUAL_REFUND_REQUIRED` + 슬랙 알람 발송
  - [ ] 💡 망취소 실패는 "돈이 빠져나간 채 취소가 안 된 상태"다. 일반 retry 로직과 카운터를 공유하면 원인 추적이 불가능하므로 전용 파이프라인으로 완전히 격리한다.
- [ ] **도출된 파라미터**
  - `cancel_retry_count` — 망취소 API 실패 횟수를 `retry_count`와 독립적으로 추적하기 위한 카운터
  - `MANUAL_REFUND_REQUIRED` — 자동화 한계를 넘어 사람이 반드시 개입해야 함을 명시하는 최종 격리 상태값

---

## 4. 공통 인프라 (행위 검증 완료 후 적용)

> 아래 항목들은 비즈니스 행위와 파라미터 도출이 완료된 이후,
> 운영 환경의 안정성을 위해 추가로 적용하는 인프라 레벨 설정이다.

- [ ] **MDC 기반 Trace-ID 로깅**
  - [ ] 요청 인입 시 고유 `Trace-ID` 생성 및 MDC 저장
  - [ ] Kotlin Coroutines 사용 시 MDC 컨텍스트 전파(`MDCContext`) 설정

- [ ] **Graceful Shutdown 설정**
  - [ ] `server.shutdown=graceful` 활성화 및 타임아웃(예: 30s) 설정
  - [ ] 워커 `SIGTERM` 수신 시 진행 중인 배치 완료 후 종료 (`SmartLifecycle` 또는 `@PreDestroy`)

- [ ] **Resilience4j 설정**
  - [ ] PG 승인 API: Circuit Breaker (에러율 임계치, Timeout 3s)
    - 💡 PG사 타임아웃 발생 시 커넥션 풀 고갈을 막기 위한 인프라 보호 장치
  - [ ] 망취소 API: Exponential Backoff Retry 설정

- [ ] **DB 마이그레이션 (Flyway / Liquibase)**
  - [ ] 행위 검증으로 도출된 최종 스키마 기준으로 마이그레이션 스크립트 작성
  - [ ] 부분 유니크 인덱스 적용 (TOCTOU 방어)
    ```sql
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

---

## 5. 행위 검증으로 도출된 최종 파라미터 목록 (ERD 입력값)

> 이 섹션은 모든 행위 검증과 테스트가 완료된 후 자연스럽게 확정된다.
> ERD 설계의 시작점이 아닌, 행위 검증의 결과물이다.

| 파라미터 | 도출된 행위 | 비고 |
|---|---|---|
| `order_id` | 결제 요청 고유 식별 | TSID/UUIDv4, Auto Increment 탈피 |
| `user_id` | 이중 결제 차단 조건 (행위 1-1) | |
| `cart_id` | 이중 결제 차단 조건 (행위 1-1) | |
| `status` | 모든 상태 전이 행위 | `PENDING` / `PROCESSING` / `SUCCESS` / `FAILED` / `CANCEL_PENDING` / `CANCELED` / `MANUAL_INTERVENTION` / `MANUAL_REFUND_REQUIRED` |
| `retry_count` | Poison Pill 격리 (행위 2-2) | 워커 선점 횟수, 기본값 0 |
| `pg_query_count` | 가짜 404 방어 (행위 2-3) | PG 단건 조회 404 횟수, `retry_count`와 분리, 기본값 0 |
| `cancel_retry_count` | 망취소 재시도 (행위 3-1) | 취소 API 실패 횟수, 기본값 0 |
| `created_at` | 좀비 PENDING 감지 (행위 2-1) | 3분 초과 판단 기준 |
| `updated_at` | 좀비 PROCESSING 감지 (행위 2-1) | 10분 초과 판단 기준, 선점 시마다 갱신 |
