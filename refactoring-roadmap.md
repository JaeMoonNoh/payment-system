# 🚀 결제 코어 시스템 헥사고날 리팩토링 로드맵

본 문서는 결제 코어 시스템의 결합도를 낮추고, 확장성을 확보하며, Mocking 라이브러리 없이 순수 상태 검증이 가능한 **Classicist(고전파) 관점의 헥사고날 아키텍처 리팩토링 지시서**입니다. 아래 명시된 4개의 단계를 **순차적으로** 수행해야 합니다.

> Phase 9 동기화 기준: 이 문서는 초기 헥사고날 리팩토링 방향을 설명하는 원본 로드맵으로 유지합니다.
> 실제 결제 정합성 리팩토링 실행 이력과 완료 여부는 `payment-core-refactoring-action-plan.md`를 기준으로 확인합니다.

## ✅ 현재 반영 상태

- [x] Step 1: 파일 분리 및 워커 설정 외부화
- [x] Step 2: `PaymentGatewayPort` 기반 PG adapter 분리
- [x] Step 3: 순수 도메인 모델과 JPA Entity/Repository Adapter 분리
- [x] Step 4: 서비스/도메인/워커 책임 분리 및 Fake 기반 테스트 구축
- [ ] 조건부 확장 항목: 결제 완료/실패 후 부가 작업용 `PaymentEventPublisher`는 실제 요구사항 확정 시 추가

---

## 📋 핵심 원칙 (Core Rules)

1. **Classicist Test:** Mocking 라이브러리(`MockK`, `Mockito`) 사용을 지양합니다. 인프라 계층을 분리한 후에는 인메모리 `Map`으로 동작하는 **Fake 객체(가짜 대역)**를 직접 테스트 코드에 구현하여 상태(State) 기반 검증을 수행합니다.
2. **Port & Adapter (Hexagonal):** 핵심 비즈니스 로직(Domain)은 Spring, JPA, 외부 API 기술을 절대 모르게 합니다. 외부 기술과의 통신은 오직 도메인이 정의한 인터페이스(Port)를 통해서만 이루어집니다.
3. **비동기 확장성 개방 (Async Port Open):** 부가 작업(알림 발송 등)은 메인 로직에 결합하지 않고, 언제든 기능을 꽂을 수 있도록 **항구(Port) 인터페이스만 개방**해 둡니다. 단, 실제 요구사항이 없다면 YAGNI 원칙에 따라 건너뜁니다.

---

## 🏃 4단계 리팩토링 스텝 (4-Step Refactoring Plan)

### 📌 [Step 1] 파일 분리 및 환경 설정 외부화

로직 변형 없이 구조적 정돈과 하드코딩 제거를 먼저 수행하여 리팩토링 안정성을 확보합니다.

#### [작업 1-1] 1파일 1클래스 원칙 적용 (물리적 분리)
- `PaymentService.kt` 내부에 뭉쳐있는 스프링 빈 클래스(`PaymentTransactionCreator`, `PaymentResultApplier` 등)를 각각 독립된 `.kt` 파일로 분리하십시오.
- 워커 파일(`CancellationWorker.kt`, `ReconciliationWorker.kt`) 내부에 결합되어 있는 `Processor` 클래스들도 개별 파일로 완전히 분리하십시오.

#### [작업 1-2] 설정 외부화 및 타입 세이프 주입 (`@ConfigurationProperties`)
- 워커 내부의 배치 사이즈(`100`), 폴링 딜레이 시간(`10초`) 등 하드코딩된 상수들을 `application.yml`로 추출하십시오.
- `WorkerProperties` 데이터 클래스를 신설하고 `@ConfigurationProperties("payment.worker")`를 부여하여 설정을 주입받도록 리팩토링하십시오.

---

### 📌 [Step 2] 유연성 확보: PG 어댑터와 비동기 이벤트 포트 개방

외부 통신 환경과의 결합도를 차단하고 향후 비동기 처리를 위한 확장 항구를 개설합니다.

#### [작업 2-1] 다중 PG사 대응을 위한 포트 분리
- 기존의 `PgClient`를 도메인 계층의 `PaymentGatewayPort` 인터페이스로 추상화하십시오.
- 기존 통신 코드는 인프라 계층의 `TossPgAdapter` 클래스로 옮기고 `PaymentGatewayPort`를 구현하도록 수정하십시오.

#### [작업 2-2] 비동기 확장 포트(Port) 신설 (YAGNI 조건부 적용)

> ⚠️ **실제 요구사항(알림톡, 포인트 적립 등)이 확정된 경우에만 수행하십시오.**
> 요구사항이 없다면 이 작업은 건너뛰고, 필요 시점에 추가하십시오.

- 결제 완료/실패 시 부가 작업을 위한 확장 지점인 `PaymentEventPublisher` 인터페이스를 정의하십시오.
- 메인 비즈니스 로직(Service)은 이 포트만 호출하게 하고, 실제 구현체는 아무 일도 하지 않거나 로그만 남기는 `DummyEventPublisher`를 인프라 계층에 두어 **비동기 처리가 들어올 항구만 개방**하십시오.

### 📌 [Step 3] 의존성 격리: 순수 도메인과 JPA 엔티티의 완전 분리

본 리팩토링의 핵심 단계이며, 프레임워크 종속성을 완전히 제거합니다.

#### [작업 3-1] 순수 도메인 모델(Domain Model) 구축
- `PaymentTransaction` 클래스에서 `@Entity`, `@Table`, `@Id` 등 모든 JPA 관련 어노테이션과 의존성을 완전히 제거하여 **순수 코틀린 객체**로 만드십시오.

#### [작업 3-2] JPA 영속성 엔티티 및 리포지토리 어댑터 신설
- 인프라 계층(`infrastructure/db`)에 데이터베이스 매핑 전용 `PaymentTransactionEntity`를 새로 만드십시오.
- 도메인 인터페이스인 `PaymentRepositoryPort`를 신설하고, 인프라 계층에 이를 구현한 `JpaPaymentRepositoryAdapter`를 구축하여 내부에서 `Entity <-> Domain` 상호 변환(Mapper)이 일어나도록 의존성을 역전(DIP)시키십시오.

#### [작업 3-3] Classicist TDD 환경 구축 (Fake 객체 구현)

> ✅ **`PaymentRepositoryPort` 인터페이스가 확정된 즉시 수행하십시오.**
> Step 4의 품질 정리는 이 Fake를 기준으로 진행하며,
> Fake 구현 중 인터페이스가 테스트하기 불편하다면 그 시점에 포트 설계를 수정하십시오.

- 테스트 패키지 내부에 메모리 `ConcurrentHashMap`으로 동작하는 `FakePaymentRepository`를 직접 구현하십시오.
- 모든 비즈니스 단위 테스트는 무거운 Spring Context나 DB를 띄우지 않고, 이 Fake 리포지토리를 주입하여 **순수 상태(State) 기반으로 정밀 검증**하도록 구성하십시오.

---

### 📌 [Step 4] 코드 품질 정리: SRP와 선언적 추상화

격리된 인프라 경계 안에서 비즈니스 코드의 가독성과 책임 분할을 완성합니다.

#### [작업 4-1] 서비스 계층의 선언적 추상화 (What 중심 설계)
- `PaymentService`가 구체적인 데이터 조작 방식(How)을 서술하지 않도록 리팩토링하십시오.
- 서비스 코드는 "데이터를 가져온다 → 도메인에 위임한다 → 포트로 이벤트를 보낸다(What)"와 같은 비즈니스 흐름 제어(Orchestration)만 담당하게 조율하십시오.

#### [작업 4-2] 단일 책임 원칙(SRP) 점검 및 가독성 확보
- 하나의 함수가 오직 하나의 일만 정밀하게 수행하는지 확인하고, 중복 및 냄새나는 코드(Code Smell)를 전면 제거하십시오.
- 전체 단위 테스트를 Fake 객체 기반으로 실행하여 초록불(Green)을 확인하십시오.
