# Payment Core Refactoring Action Plan

이 문서는 현재 Kotlin + JPA 기반 결제 코어를 운영 가능한 수준으로 끌어올리기 위한 리팩토링 실행 순서를 정의한다.

우선순위는 다음 기준으로 판단한다.

1. 결제 금액 정합성에 직접 영향을 주는가
2. 이중 결제, 누락 결제, 미환불 같은 운영 사고로 이어질 수 있는가
3. 문서, DB 스키마, 도메인 코드, 테스트 사이의 계약이 서로 어긋나 있는가
4. 이후 리팩토링의 기준선이 되는 테스트 신뢰도를 높이는가

---

## Phase 0. 테스트 기준선 복구

목표: 리팩토링 전후에 코드가 실제로 좋아졌는지 확인할 수 있는 기준선을 먼저 만든다.

- [x] `./gradlew test --rerun-tasks`가 로컬에서 안정적으로 실행되도록 테스트 환경을 정리한다.
- [x] `PaymentCoreApplicationTests`의 Testcontainers 의존성을 명확히 한다.
  - Docker가 필요한 통합 테스트와 순수 단위 테스트를 분리한다.
  - Docker가 없을 때 실패 메시지가 명확하도록 조건부 실행 또는 태깅을 검토한다.
- [x] `TossPgAdapterResilienceTest`, `MDCFilterTest`가 로컬 PostgreSQL `localhost:5432`에 붙지 않도록 테스트 프로필을 정리한다.
  - `@ActiveProfiles("test")`
  - Flyway 비활성화 또는 Testcontainers datasource 강제 주입
  - 필요 시 web slice test로 축소
- [x] 테스트 프로필에서 워커 자동 실행을 비활성화해 테스트 context가 배치 루프를 시작하지 않도록 한다.
- [x] 단위 테스트와 통합 테스트 실행 명령을 README에 분리해서 적는다.
  - 예: `./gradlew test`
  - 현재 통합 테스트는 Testcontainers 기반이며 Docker가 없는 환경에서는 skip된다.

완료 기준:

- 순수 단위 테스트가 DB, Docker 없이 통과한다.
- 통합 테스트는 필요한 외부 조건이 명확하다.
- 실패가 환경 문제인지 코드 문제인지 즉시 구분 가능하다.

---

## Phase 1. 상태 계약과 DB 인덱스 정렬

목표: 이중 결제 방어의 핵심 계약을 문서, enum, 포트, DB 인덱스에서 동일하게 맞춘다.

정리된 정책:

- 같은 `user_id + cart_id`에 대해 아직 결제 정합성이 확정되지 않은 건은 새 결제를 막는다.
- 중복 결제 차단 상태는 `PENDING`, `PROCESSING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED`이다.
- `SUCCESS`, `FAILED`, `CANCELED`는 정합성이 확정된 상태로 보고 새 결제를 허용한다.

기존 문제:

- 문서와 마이그레이션은 active 상태를 `PENDING`, `UNKNOWN`으로 본다.
- `PaymentStatus` enum에는 `UNKNOWN`이 없다.
- `PaymentRepositoryPort.findActiveByUserIdAndCartId` 기본값은 `PENDING`, `PROCESSING`이다.
- partial unique index는 `PROCESSING`, `CANCEL_PENDING`을 active로 보지 않는다.

작업:

- [x] 결제 active 상태의 정의를 확정한다.
  - `PENDING`, `PROCESSING`, `CANCEL_PENDING`, `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED`
  - `UNKNOWN`은 별도 상태값으로 쓰지 않는다.
- [x] `PaymentStatus` enum에 중복 결제 차단 상태 목록을 명시한다.
- [x] `PaymentRepositoryPort.findActiveByUserIdAndCartId`의 기본 active 상태 목록을 DB 인덱스와 동일하게 맞춘다.
- [x] Flyway 초기 마이그레이션의 active partial unique index를 수정한다.
- [x] TOCTOU 충돌이 트랜잭션 커밋 시점까지 밀리지 않도록 `createPending`에서 `saveAndFlush`를 사용한다.
- [x] 중복 결제 테스트를 보강한다.
  - `PENDING` 중복 차단
  - `PROCESSING` 중복 차단
  - `CANCEL_PENDING` 중복 차단
  - `MANUAL_INTERVENTION` 중복 차단
  - `MANUAL_REFUND_REQUIRED` 중복 차단
  - `SUCCESS`, `FAILED`, `CANCELED` 이후 재결제 허용

완료 기준:

- active 상태 정의가 문서, 코드, DB에서 하나로 통일된다.
- 이중 결제 방어 정책이 테스트로 고정된다.

---

## Phase 2. PG 승인 재시도와 멱등성 정책 정리

목표: PG 승인 API가 이중 승인 사고를 만들지 않도록 재시도 정책을 명확히 한다.

현재 문제:

- 설계 문서는 승인 API 타임아웃 시 재시도하지 않는다고 설명한다.
- 현재 `TossPgAdapter.requestApproval`은 Resilience4j retry를 탄다.
- PG 승인 요청이 완전 멱등인지 코드상 보장되지 않는다.

작업:

- [ ] 승인 API에 retry를 적용할지 정책을 확정한다.
  - 추천안: 승인 API는 자동 retry 금지
  - retry를 허용하려면 PG idempotency key 또는 `orderId` 기반 멱등 보장을 명시한다.
- [ ] `requestApproval`과 `checkStatus`, `cancelPayment`의 resilience 설정을 분리한다.
  - 승인: timeout + circuit breaker 중심
  - 조회: retry 허용 가능
  - 취소: retry + exponential backoff 허용
- [ ] 승인 API timeout은 `PgApprovalResult.Timeout`으로 반환하고, 내부 상태는 `PENDING` 유지한다.
- [ ] 승인 실패와 timeout을 테스트에서 분리한다.
- [ ] README 또는 아키텍처 문서에 PG 승인 멱등성 정책을 명시한다.

완료 기준:

- 승인 API가 임의 재시도로 두 번 승인될 가능성을 코드와 설정 차원에서 차단한다.
- PG 호출별 resilience 정책이 서로 분리된다.

---

## Phase 3. Toss PG 응답 매핑 정확화

목표: PG 실제 응답을 도메인 결과로 정확히 변환한다.

현재 문제:

- `checkStatus`에서 HTTP 404가 `PgQueryResult.NotFound`로 변환되지 않고 `Error`로 떨어질 가능성이 크다.
- `PgConfirmResponse.status`를 읽지만 성공/실패 분기에 거의 사용하지 않는다.
- `cancelPayment`는 실제 취소 API가 아니라 성공 mock이다.

작업:

- [ ] Toss 결제 조회 응답의 상태값을 도메인 결과로 매핑한다.
  - 결제 완료 상태 → `PgQueryResult.Success`
  - 명시적 실패 상태 → `PgQueryResult.Failed`
  - HTTP 404 → `PgQueryResult.NotFound`
  - 네트워크 timeout → `PgQueryResult.Timeout`
  - 나머지 예외 → `PgQueryResult.Error`
- [ ] `requestApproval`에서도 응답 status를 확인한다.
  - 응답 body가 null이거나 알 수 없는 상태면 성공으로 간주하지 않는다.
- [ ] Toss 취소 API를 실제 구현한다.
  - 취소 성공 → `PgCancelResult.Success`
  - 취소 실패 → `PgCancelResult.Failed`
  - timeout/network → `PgCancelResult.Error`
- [ ] MockRestServiceServer 기반 어댑터 테스트를 보강한다.
  - 200 + DONE
  - 200 + FAILED 계열
  - 404
  - 500
  - timeout

완료 기준:

- 문서의 가짜 404 방어가 실제 PG 어댑터에서도 동작한다.
- PG 응답을 무조건 성공으로 보는 경로가 사라진다.

---

## Phase 4. 워커 카운터 의미 재정의 및 구현 정렬

목표: `retry_count`, `pg_query_count`, `cancel_retry_count`의 의미가 문서와 코드에서 일치하도록 만든다.

현재 문제:

- 문서상 `retry_count`는 워커 선점 횟수다.
- 현재 코드는 선점 시가 아니라 timeout/error 결과 처리 시 `retryCount`를 증가시킨다.
- 문서상 `cancel_retry_count`는 취소 대상 선점 또는 재시도 횟수인데, 현재 코드는 취소 실패 후 증가시킨다.

작업:

- [ ] 각 카운터의 의미를 확정한다.
  - 추천안:
    - `retry_count`: reconciliation worker가 선점한 횟수
    - `pg_query_count`: PG 조회에서 404를 받은 횟수
    - `cancel_retry_count`: 취소 API 호출 실패 횟수
- [ ] 확정한 의미에 따라 문서 또는 코드를 수정한다.
- [ ] `claimZombies`에서 `PROCESSING` 전이와 `retry_count++`를 하나의 DB 트랜잭션으로 처리한다.
- [ ] `recordFake404`는 `pg_query_count`만 증가시키고 `retry_count` 의미를 침범하지 않게 한다.
- [ ] 취소 워커는 실패 시에만 `cancel_retry_count++` 할지, 선점 시마다 증가시킬지 명확히 정한다.
- [ ] 카운터별 임계치 도달 테스트를 추가한다.
  - `retry_count >= 5`
  - `pg_query_count >= 5`
  - `cancel_retry_count >= 5`

완료 기준:

- 카운터 하나가 두 가지 의미를 갖지 않는다.
- 운영자가 컬럼만 보고 장애 원인을 추론할 수 있다.

---

## Phase 5. 워커 상태 업데이트를 조건부 업데이트로 강화

목표: 웹훅, 승인 API, 워커가 동시에 같은 결제 건을 처리해도 상태를 역행시키지 않게 한다.

현재 문제:

- `processGatheredResults`는 `findById` 후 도메인 객체를 변경하고 `save`한다.
- 외부 PG 조회 중 웹훅이 먼저 상태를 바꾼 경우, 워커가 나중에 저장하면서 최신 상태를 덮어쓸 가능성을 점검해야 한다.

작업:

- [ ] reconciliation 결과 반영 시 `expectedStatus = PROCESSING` 조건을 강제한다.
- [ ] cancellation 결과 반영 시 `expectedStatus = CANCEL_PENDING` 조건을 강제한다.
- [ ] bulk update에도 expected status 조건을 포함한다.
- [ ] `save` 기반 전체 교체가 최신 상태를 덮어쓰지 않는지 점검한다.
- [ ] 레이스 테스트를 추가한다.
  - 워커가 PG 조회 중 웹훅이 `SUCCESS` 처리
  - 워커가 PG 조회 중 승인 API 결과 반영
  - 취소 워커 처리 중 수동 환불 상태 변경

완료 기준:

- 상태 업데이트는 항상 현재 상태 조건을 포함한다.
- 오래된 도메인 스냅샷이 최신 DB 상태를 덮어쓰지 않는다.

---

## Phase 6. 웹훅 보안과 멱등성 보강

목표: 외부에서 열린 `/webhook` 엔드포인트를 운영 수준으로 방어한다.

작업:

- [ ] signature 비교를 constant-time 방식으로 바꾼다.
- [ ] webhook timestamp 또는 nonce가 있다면 replay attack 방어를 추가한다.
- [ ] 알 수 없는 webhook status를 조용히 무시할지, 경고 로그와 400을 반환할지 정책을 정한다.
- [ ] 웹훅 상태 반영은 `PENDING` 외에 `PROCESSING`에도 허용할지 검토한다.
  - PG 조회 워커가 선점한 직후 웹훅이 도착할 수 있다.
- [ ] 웹훅 로그에 signature 원문을 남기지 않는다.
- [ ] 웹훅 테스트를 추가한다.
  - 정상 서명
  - 잘못된 서명
  - replay
  - 이미 처리된 주문에 대한 중복 webhook

완료 기준:

- 웹훅이 임의 성공 처리 통로가 되지 않는다.
- 중복 webhook이 와도 상태가 역행하지 않는다.

---

## Phase 7. 트랜잭션 경계 검증

목표: 문서의 핵심 원칙인 "외부 PG I/O 중 DB 커넥션 비점유"를 테스트로 고정한다.

작업:

- [ ] `PaymentService.authorize`가 직접 `@Transactional`을 갖지 않는 구조를 유지한다.
- [ ] `PaymentTransactionCreator.createPending`만 TX 1을 담당한다.
- [ ] `PaymentResultApplier.apply`만 TX 2를 담당한다.
- [ ] PG 호출 시점에 active transaction이 없는지 테스트한다.
- [ ] 워커의 claim, external call, result apply 단계가 트랜잭션으로 분리되어 있는지 테스트한다.

완료 기준:

- 외부 네트워크 지연이 DB 커넥션 점유로 이어지지 않는다.
- 트랜잭션 경계가 코드 리뷰가 아니라 테스트로 검증된다.

---

## Phase 8. 운영 관측성과 수동 개입 플로우 정리

목표: 자동화가 실패했을 때 운영자가 무엇을 봐야 하고 무엇을 해야 하는지 명확히 한다.

작업:

- [ ] `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED` 전환 시 알림 포트를 추가한다.
  - 당장 Slack 구현이 부담이면 `PaymentAlertPort` 인터페이스부터 둔다.
- [ ] 상태 전이 로그에 `orderId`, 이전 상태, 다음 상태, 원인, 카운터 값을 남긴다.
- [ ] 민감 정보는 로그에서 제거한다.
  - 카드번호
  - 고객 식별번호
  - webhook signature
  - PG secret key
- [ ] 운영 조회용 쿼리 또는 간단한 admin API 후보를 문서화한다.
  - 장기 `PENDING`
  - 장기 `PROCESSING`
  - `CANCEL_PENDING`
  - 수동 개입 상태

완료 기준:

- 자동 복구 실패 건을 사람이 추적할 수 있다.
- 로그만 보고도 상태 전이 원인을 파악할 수 있다.

---

## Phase 9. 문서 동기화

목표: 리팩토링 결과가 문서와 어긋나지 않게 정리한다.

작업:

- [ ] `payment-core-architecture-rationale.md`의 상태 다이어그램을 최종 코드와 맞춘다.
- [ ] `payment-core-implementation-checklist-final.md`의 체크박스를 실제 구현 상태에 맞게 갱신한다.
- [ ] `payment-core-code-refactoring.md`에서 완료된 항목과 남은 항목을 분리한다.
- [ ] `refactoring-roadmap.md`와 이 문서의 역할을 구분한다.
  - `refactoring-roadmap.md`: 큰 방향
  - `payment-core-refactoring-action-plan.md`: 실행 순서
- [ ] README에 실행 방법, 테스트 방법, 필요한 인프라를 정리한다.

완료 기준:

- 문서가 과거 설계 의도에 머무르지 않고 현재 코드의 계약을 설명한다.

---

## 추천 실행 순서 요약

1. Phase 0. 테스트 기준선 복구
2. Phase 1. 상태 계약과 DB 인덱스 정렬
3. Phase 2. PG 승인 재시도와 멱등성 정책 정리
4. Phase 3. Toss PG 응답 매핑 정확화
5. Phase 4. 워커 카운터 의미 재정의 및 구현 정렬
6. Phase 5. 워커 상태 업데이트를 조건부 업데이트로 강화
7. Phase 6. 웹훅 보안과 멱등성 보강
8. Phase 7. 트랜잭션 경계 검증
9. Phase 8. 운영 관측성과 수동 개입 플로우 정리
10. Phase 9. 문서 동기화

---

## 첫 번째 PR 권장 범위

첫 PR은 너무 크게 잡지 않는다.

추천 범위:

- 테스트 프로필 정리
- active 상태 정의 확정
- `PaymentStatus`, `PaymentRepositoryPort`, partial unique index 정렬
- 중복 결제 테스트 보강

이 범위를 먼저 끝내면 이후 PG 어댑터와 워커 리팩토링을 더 안전하게 진행할 수 있다.
