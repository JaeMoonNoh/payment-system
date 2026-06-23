# 결제 코어 도메인 구현 체크리스트 (Phase 9 동기화)

> 이 문서는 최초 구현 체크리스트를 현재 Kotlin + JPA 코드 기준으로 동기화한 버전이다.
> 체크된 항목은 테스트 또는 코드로 검증된 구현 범위이고, 미체크 항목은 운영 연동 단계에서 남겨 둔 후속 과제다.

## 1. 기능 A: 결제 승인 비즈니스 룰

### 행위 1-1. 중복 결제 원천 차단

- [x] 동일 유저가 동일 장바구니로 결제를 시도할 때 active 결제가 있으면 신규 결제를 차단한다.
- [x] active 상태를 `PENDING`, `PROCESSING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED`로 통일했다.
- [x] `PaymentRepositoryPort.findActiveByUserIdAndCartId` 기본 상태 목록과 DB partial unique index를 동일하게 맞췄다.
- [x] `saveAndFlush`로 TOCTOU 충돌을 조기에 감지한다.
- [x] `DataIntegrityViolationException`을 `ConflictException`으로 변환한다.
- [x] 중복 결제 단위 테스트를 추가했다.

도출된 파라미터:

| 파라미터 | 의미 |
|---|---|
| `user_id` | 유저 단위 중복 결제 차단 조건 |
| `cart_id` | 장바구니 단위 중복 결제 차단 조건 |
| `status` | active/terminal 상태 판별 |
| `order_id` | 결제 요청 고유 식별자 |

### 행위 1-2. 외부 통신 중 DB 커넥션 비점유

- [x] `PaymentTransactionCreator.createPending`만 결제 생성 트랜잭션을 담당한다.
- [x] `PaymentService.authorize`는 직접 `@Transactional`을 갖지 않는다.
- [x] PG 승인 호출은 DB 트랜잭션 밖에서 수행된다.
- [x] Fake PG를 통해 승인 호출 시점에 활성 트랜잭션이 없음을 테스트했다.

### 행위 1-3. PG 승인 결과의 멱등적 반영

- [x] PG 승인 성공/실패 반영은 `WHERE status = 'PENDING'` 조건으로 수행한다.
- [x] `rows_affected == 0`이면 현재 상태를 재조회해 웹훅 선처리 여부를 판단한다.
- [x] 승인 API 타임아웃은 자동 재시도하지 않고 `PENDING`을 유지한다.
- [x] 승인 timeout과 명시적 실패를 별도 결과로 분리했다.

## 2. 기능 B: 결제망 보정 워커

### 행위 2-1. 좀비 트랜잭션 자가 치유

- [x] 오래된 `PENDING`과 stale `PROCESSING` 건을 보정 대상으로 선점한다.
- [x] DB 선점 쿼리에 `FOR UPDATE SKIP LOCKED`를 사용한다.
- [x] 선점 시 `PROCESSING`으로 전이하고 `retry_count`를 증가시킨다.
- [x] 워커 선점, PG 조회, 결과 반영 트랜잭션을 분리했다.

### 행위 2-2. Poison Pill 격리

- [x] `retry_count`를 워커 선점 횟수로 정의했다.
- [x] `retry_count >= 5` 도달 시 `MANUAL_INTERVENTION`으로 격리한다.
- [x] `MANUAL_INTERVENTION` 건은 이후 보정 워커 대상에서 제외한다.
- [x] `PaymentAlertPort`를 통해 수동 개입 알림 경계를 호출한다.

### 행위 2-3. 가짜 404 판별

- [x] PG 단건 조회 404는 즉시 실패로 처리하지 않는다.
- [x] 404 응답은 `pg_query_count`만 증가시키고 `retry_count`와 분리한다.
- [x] `pg_query_count >= 5` 도달 시 `MANUAL_INTERVENTION`으로 격리한다.
- [x] Toss 404 응답은 `PgQueryResult.NotFound`로 매핑한다.

### 행위 2-4. PG 응답별 상태 동기화

- [x] PG `DONE` 응답은 내부 `SUCCESS`로 매핑한다.
- [x] PG `ABORTED`, `EXPIRED`, `CANCELED` 응답은 내부 `FAILED`로 매핑한다.
- [x] 보정 결과 반영은 `WHERE status = 'PROCESSING'` 조건으로 수행한다.
- [x] 웹훅이나 다른 워커가 먼저 terminal 상태를 만든 경우 최신 상태를 덮어쓰지 않는다.
- [ ] 재고/한도 초과 같은 실제 비즈니스 룰 기반 망취소 트리거는 아직 도메인 요구사항이 확정되지 않아 후속 과제로 둔다.

## 3. 기능 C: 망취소 전용 워커

- [x] `CANCEL_PENDING` 건을 전용 워커가 선점한다.
- [x] 취소 PG 호출은 DB 트랜잭션 밖에서 수행된다.
- [x] Toss 취소 API는 주문 조회로 `paymentKey`를 얻은 뒤 `/payments/{paymentKey}/cancel`을 호출한다.
- [x] 취소 성공 시 `WHERE status = 'CANCEL_PENDING'` 조건으로 `CANCELED`로 전이한다.
- [x] 취소 실패 시에만 `cancel_retry_count`를 증가시킨다.
- [x] `cancel_retry_count >= 5` 도달 시 `MANUAL_REFUND_REQUIRED`로 격상한다.
- [x] `MANUAL_REFUND_REQUIRED` 전환 시 `PaymentAlertPort`를 호출한다.

## 4. 웹훅 보안 및 멱등성

- [x] raw payload와 `X-PG-Timestamp` 기반 HMAC-SHA256 서명을 검증한다.
- [x] signature 비교는 constant-time 방식으로 수행한다.
- [x] timestamp 허용 범위를 벗어난 요청은 replay attack으로 보고 거절한다.
- [x] signature 원문은 로그에 남기지 않는다.
- [x] 웹훅 상태 반영은 `PENDING`과 `PROCESSING`에서만 허용한다.
- [x] 알 수 없는 webhook status는 `400 Bad Request`로 거절한다.
- [x] terminal 상태에 대한 중복 웹훅은 멱등적으로 처리한다.

## 5. 공통 인프라

- [x] MDC 기반 traceId 필터를 추가했다.
- [x] `server.shutdown=graceful`을 활성화했다.
- [x] 보정/취소 워커는 `SmartLifecycle` 기반으로 자동 시작 여부와 종료 흐름을 제어한다.
- [x] 워커 설정은 `payment.worker` `@ConfigurationProperties`로 외부화했다.
- [x] PG 승인 API는 circuit breaker만 적용하고 retry를 적용하지 않는다.
- [x] PG 조회와 PG 취소 API는 별도 retry/circuit breaker 정책을 사용한다.
- [x] Flyway 초기 마이그레이션에 최종 스키마와 active partial unique index를 반영했다.
- [x] 테스트 프로필에서 워커 자동 실행을 비활성화했다.

## 6. 카운터 의미

| 컬럼명 | 현재 의미 | 임계치 도달 시 |
|---|---|---|
| `retry_count` | 보정 워커가 이 건을 선점한 총 횟수 | `MANUAL_INTERVENTION` |
| `pg_query_count` | PG 단건 조회에서 404를 받은 횟수 | `MANUAL_INTERVENTION` |
| `cancel_retry_count` | 취소 API 호출 실패 횟수 | `MANUAL_REFUND_REQUIRED` |

## 7. 남은 운영 과제

- [ ] `PaymentAlertPort`의 실제 Slack/PagerDuty/알림톡 어댑터 구현
- [ ] 운영자가 수동 개입 대상을 조회하고 처리할 수 있는 admin API 또는 backoffice 화면
- [ ] 실제 PG sandbox 환경 기반 E2E 테스트
- [ ] 운영 secret 관리 체계 적용
