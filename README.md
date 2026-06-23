# payment-system

Kotlin + Spring Boot + JPA 기반 결제 코어 실험 프로젝트입니다.

이 프로젝트는 단순 CRUD 결제 예제가 아니라, 결제 도메인에서 자주 터지는 정합성 문제를
상태 머신, 트랜잭션 경계, 보정 워커, 웹훅 보안으로 방어하는 구조를 보여주는 데 초점을 둡니다.

## 구현 범위

- 결제 승인 요청을 `PENDING`으로 먼저 저장하고, 외부 PG 승인 호출은 DB 트랜잭션 밖에서 수행합니다.
- `user_id + cart_id` 기준 active 결제를 선행 조회와 partial unique index로 이중 차단합니다.
- PG 승인 API는 자동 재시도하지 않고, 타임아웃 시 `PENDING`을 유지한 뒤 보정 워커가 복구합니다.
- 보정 워커는 `PENDING`/stale `PROCESSING` 건을 선점하고, PG 단건 조회 결과를 `PROCESSING` 조건으로 반영합니다.
- PG 404는 즉시 실패로 보지 않고 `pg_query_count`로 누적한 뒤 수동 개입 상태로 격리합니다.
- 망취소 실패 건은 `CANCEL_PENDING`으로 분리하고, 취소 워커가 `cancel_retry_count`를 독립적으로 관리합니다.
- 웹훅은 HMAC 서명과 timestamp replay 방어를 통과해야 하며, `PENDING`/`PROCESSING`에서만 상태를 반영합니다.
- `MANUAL_INTERVENTION`, `MANUAL_REFUND_REQUIRED` 전환은 `PaymentAlertPort`를 통해 알림 경계로 분리했습니다.

## 아키텍처 문서

- [payment-core-architecture-rationale.md](payment-core-architecture-rationale.md): 현재 코드 기준의 상태 전이, 트랜잭션 경계, 장애 방어 전략
- [payment-core-refactoring-action-plan.md](payment-core-refactoring-action-plan.md): Phase 0~9 리팩토링 실행 이력과 검증 기준
- [payment-core-implementation-checklist-final.md](payment-core-implementation-checklist-final.md): 행위 중심 구현 체크리스트와 현재 구현/남은 항목
- [payment-core-code-refactoring.md](payment-core-code-refactoring.md): 코드 구조 개선 방향과 완료/후속 개선 항목
- [refactoring-roadmap.md](refactoring-roadmap.md): 초기 헥사고날 리팩토링 로드맵

## 실행 인프라

로컬 애플리케이션 실행에는 PostgreSQL이 필요합니다.

- DB URL: `jdbc:postgresql://localhost:5432/payment`
- DB username/password: `payment` / `payment`
- Flyway migration: `src/main/resources/db/migration`
- PG API key: `PG_API_KEY` 환경변수로 주입합니다. 운영 secret은 코드와 git에 저장하지 않습니다.
- Webhook timestamp 허용 범위: `WEBHOOK_ALLOWED_CLOCK_SKEW_SECONDS`, 기본값 300초

애플리케이션 실행:

```bash
export PG_API_KEY=replace-with-local-secret
./gradlew bootRun
```

## 테스트

기본 검증은 아래 명령으로 실행합니다.

```bash
./gradlew test
```

리팩토링 중 캐시 없이 전체 기준선을 확인하려면 아래 명령을 사용합니다.

```bash
./gradlew test --rerun-tasks
```

테스트 구성은 다음 기준으로 분리합니다.

- 순수 도메인 테스트는 Spring Context, DB, Docker 없이 Fake Port 기반으로 실행됩니다.
- `TossPgAdapterResilienceTest`는 REST client slice 테스트로 격리되어 로컬 PostgreSQL에 접속하지 않습니다.
- `MDCFilterTest`는 Spring Context 없이 필터 단위 테스트로 실행됩니다.
- `PaymentCoreApplicationTests`는 Testcontainers 기반 통합 테스트입니다. Docker가 없는 환경에서는 Testcontainers 설정에 의해 skip됩니다.
- test profile에서는 `payment.worker.enabled=false`로 백그라운드 워커 자동 실행을 막습니다.

## 현재 상태

Phase 0~8의 코드 리팩토링은 완료되었고, Phase 9에서 문서를 현재 구현 상태에 맞게 동기화했습니다.
남은 작업은 실제 Slack/PagerDuty 어댑터, 운영 admin API, 실 PG sandbox 기반 E2E 검증처럼 운영 연결에 가까운 항목입니다.
