# payment-system

Kotlin + Spring Boot + JPA 기반 결제 코어 실험 프로젝트입니다.

## Test

기본 검증은 아래 명령으로 실행합니다.

```bash
./gradlew test
```

테스트 구성은 다음 기준으로 분리합니다.

- 순수 도메인 테스트는 Spring Context, DB, Docker 없이 실행됩니다.
- `TossPgAdapterResilienceTest`는 REST client slice 테스트로 격리되어 로컬 PostgreSQL에 접속하지 않습니다.
- `MDCFilterTest`는 Spring Context 없이 필터 단위 테스트로 실행됩니다.
- `PaymentCoreApplicationTests`는 Testcontainers 기반 통합 테스트입니다. Docker가 없는 환경에서는 Testcontainers 설정에 의해 skip됩니다.

리팩토링 중 캐시 없이 전체 기준선을 확인하려면 아래 명령을 사용합니다.

```bash
./gradlew test --rerun-tasks
```
