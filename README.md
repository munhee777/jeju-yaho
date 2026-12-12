# 🌴 제주 야호 (JEJU YAHO)

> 제주 숙소 예약과 관광지 탐색을 한 곳에서 하는 풀스택 웹 서비스

게스트 · 숙소 관리자(호스트) · 총괄 관리자 세 가지 권한을 제공합니다

- **팀 프로젝트:** 2026.09.28 ~ 2026.10.10 (2인)
- **개인 리팩토링:** 팀 프로젝트 종료 후, 직접 재현한 문제를 고치고 테스트로 검증 (조문희)

[시연 영상](https://drive.google.com/file/d/1aLvJOjhpbnPIAw_CgQL5NRQCfP8i47C7/view?usp=share_link) (팀 프로젝트 종료 시점 화면)

## 📸 화면 미리보기

배포 없이도 볼 수 있도록 로컬에서 실행한 현재 화면을 담았습니다.

<div align="center">
<img src="docs/screenshots/home.jpg" width="820" alt="메인 화면">
</div>

<table>
<tr>
<td width="50%"><img src="docs/screenshots/search.jpg" alt="숙소 검색 화면"></td>
<td width="50%"><img src="docs/screenshots/stay-detail.jpg" alt="숙소 상세 화면"></td>
</tr>
<tr>
<td align="center">숙소 검색: 지역·종류 필터, 잔여 객실</td>
<td align="center">숙소 상세: 사진, 체크인 정보, 리뷰</td>
</tr>
<tr>
<td><img src="docs/screenshots/reservation.jpg" alt="예약 및 결제 화면"></td>
<td><img src="docs/screenshots/nearby.jpg" alt="주변 관광지 화면"></td>
</tr>
<tr>
<td align="center">예약·결제: 토스페이먼츠 (테스트 환경)</td>
<td align="center">주변 관광지: 숙소 반경 20km (Redis GEO)</td>
</tr>
<tr>
<td colspan="2" align="center"><img src="docs/screenshots/chat.jpg" width="820" alt="AI 챗봇 화면"></td>
</tr>
<tr>
<td colspan="2" align="center">AI 챗봇: DB에서 조회한 숙소를 근거로 추천 (Spring AI Tool Calling)</td>
</tr>
</table>

---

## 🔧 리팩토링

### 1. 예약 동시성: 초과 판매 차단

팀 프로젝트에서는 Redisson 분산 락으로 동시 예약을 막았습니다. 다시 검증해 보니 두 가지 상황에서 초과 판매가 발생했습니다.

| 원인 | 해결 |
|---|---|
| 락 유지 시간이 3초로 고정돼, 처리가 길어지면 작업 중에 락이 풀림 | 유지 시간을 지정하지 않아 Redisson watchdog이 작업이 끝날 때까지 락을 연장 |
| 방어선이 Redis 락 하나뿐이고, 재고를 읽어 계산한 값으로 덮어씀 | `재고 > 0`일 때만 차감하는 조건부 UPDATE를 DB의 최종 방어선으로 추가 |

예약 확정·선점 해제·취소가 겹쳐 재고가 두 번 반환되지 않도록, 예약 행을 잠그고 다시 읽습니다.

![동시 1,000건 예약의 개선 전후 비교](docs/perf/reservation-load-before-after.png)

원본 수치: [reservation-load-raw.tsv](docs/perf/reservation-load-raw.tsv)

### 2. 결제 흐름 재설계와 환불

- **재고 선점:** 결제 전에 재고를 먼저 잡고 `PENDING` 예약을 만듭니다. 15분 안에 결제되지 않으면 스케줄러가 해제합니다.
- **금액 검증:** 결제 금액은 클라이언트 값이 아니라 서버가 계산한 값으로 검증합니다.
- **실패 처리:** 토스가 결제를 거절하면 재고를 즉시 반환합니다. 타임아웃처럼 결과가 불확실하면 `PENDING`을 유지합니다.
- **환불:** 취소 시점별 환불 정책을 적용합니다. 환불에 실패하면 예약을 유지하고, 멱등성 키로 중복 환불을 막습니다.

### 3. 캐시 정합성

숙소 목록 캐시를 비우는 곳이 없어, 예약해도 최대 10분 동안 예전 재고가 보였습니다. 재고나 목록 정보를 바꾸는 작업이 **커밋된 뒤** 캐시를 비우도록 고쳤습니다.

### 4. AI 챗봇: Spring AI + Tool Calling

기존 챗봇은 숙소를 묻는 질문에 "검색 바를 이용하세요"라는 고정 답변만 했습니다. 이제 모델이 조회 도구를 호출해 **DB 데이터를 근거로** 답합니다.

- **도구:** 숙소 검색(지역·유형·날짜·인원·특징), 객실별 잔여 조회
- **데이터 일치:** 검색 화면과 같은 서비스를 호출해 승인 여부와 재고 계산이 동일합니다.
- **추천 근거:** 비어 있던 숙소 소개글을 TourAPI로 채우고, "바다" 같은 특징이 일치한 문장을 모델에 전달합니다.
- **입력 제한:** 브라우저가 보내는 대화 이력은 역할, 개수, 길이를 서버에서 제한합니다.
- **한계:** 도구 결과 밖의 숙소를 말하지 않는 것은 시스템 프롬프트에 의존하며, 서버가 답변을 검사하지는 않습니다.

### 5. 보안과 안정성

- 무시되던 `@PreAuthorize`를 활성화하고, 인증 없이 열려 있던 API 범위를 줄였습니다.
- 결제 없이 예약이 생성되던 API를 제거했습니다.
- 에러 응답 형식을 통일하고, 예상하지 못한 오류의 내부 내용은 숨겼습니다.
- 로그인 실패 메시지를 통일해 가입 여부가 드러나지 않게 했습니다.
- 객실 재고가 90일 뒤에 바닥나던 문제를, 매일 빠진 날짜를 채우는 방식으로 해결했습니다.

### 6. 로그인 세션

| 항목 | 이전 | 이후 |
|---|---|---|
| 액세스 토큰 | `localStorage`에 저장 | 메모리에만 보관, 새로고침하면 리프레시 쿠키로 다시 발급 |
| 리프레시 토큰 | 일부 API가 응답 본문에도 담아 `localStorage`에 저장됨 | `HttpOnly` 쿠키로만 전달 |
| 만료 시간 | 24시간 | 30분, 만료되면 자동 재발급 후 원래 요청 재시도 |
| 로그아웃 | 화면에서만 토큰 삭제 | 서버의 리프레시 토큰을 폐기하고 쿠키 삭제 |
| 탈퇴 · 비밀번호 재설정 | 리프레시 토큰이 남음 | 서버에서 폐기 |
| 카카오 로그인 | 이동 주소에 액세스 토큰 포함 | 주소에서 토큰 제거 |

**남은 한계:** 메모리 보관은 토큰을 읽어 가기 어렵게 하지만, XSS가 사용자 대신 요청을 보내는 것까지 막지는 못합니다. 이미 발급한 액세스 토큰은 만료까지 유효합니다. 다른 탭의 로그아웃은 바로 반영되지 않습니다. HTTPS를 적용하기 전이라 쿠키의 `Secure` 속성은 꺼져 있습니다.

### 7. 테스트

Testcontainers로 Oracle과 Redis를 띄워, 로컬 DB 없이 통합 테스트를 실행합니다.

```bash
./gradlew test
```

비밀 설정 파일이 없어도 실행됩니다. Docker가 꺼져 있으면 컨테이너가 필요한 테스트는 건너뜁니다. 프론트엔드 의존성(`npm install`)이 먼저 설치돼 있어야 합니다. 동시 1,000건 부하 측정은 따로 실행합니다.

```bash
LOAD_TEST=true ./gradlew test --tests '*ReservationLoadTest'
```

---

## ✨ 주요 기능

| 권한 | 기능 |
|---|---|
| 게스트 | 이메일 가입·인증, 카카오 로그인, 숙소 검색·필터·지도, 예약·토스 결제·취소, 리뷰, 찜, 관광지 탐색, 숙소 반경 20km 관광지(Redis GEO), 날씨, AI 챗봇 |
| 호스트 | 숙소·객실 등록과 관리, 예약 현황과 매출 확인, 리뷰 답글 |
| 총괄 관리자 | 숙소 승인·반려, 파트너 관리 |

예약 확정, 숙소 승인·반려 시에는 안내 메일을 보냅니다.

---

## 🛠 기술 스택

| 영역 | 기술 |
|---|---|
| Frontend | React 19, TypeScript, Vite, React Router, Axios |
| Backend | Java 21, Spring Boot 4.1, Spring Security(JWT), Spring Data JPA, QueryDSL |
| Data | Oracle, Redis(캐시 · Redisson 분산 락 · GEO) |
| AI | Spring AI 2.0, OpenAI `gpt-4o-mini` |
| 외부 API | 토스페이먼츠, 카카오 로그인·지도, OpenWeather, 한국관광공사 TourAPI |
| 테스트 · CI/CD | JUnit 5, Testcontainers, k6, GitHub Actions |

---

## 🏗 구조

```mermaid
flowchart LR
    U[브라우저<br/>React SPA] --> S[Spring Boot]
    S --> O[(Oracle)]
    S --> R[(Redis<br/>캐시 · 분산 락 · GEO)]
    S --> T[토스페이먼츠]
    S --> K[카카오 로그인]
    S --> W[OpenWeather]
    S --> A[OpenAI]
    A -. Tool Calling .-> S
```

React 빌드 결과물을 Spring Boot가 함께 서빙하는 단일 서버 구조입니다.

```mermaid
erDiagram
    ROLES ||--o{ MEMBER : ""
    MEMBER ||--o{ ACCOMMODATION : "호스트"
    ACCOMMODATION ||--o{ ROOM : ""
    ROOM ||--o{ ROOM_IMAGE : ""
    ROOM ||--o{ ROOM_INVENTORY : "날짜별 재고"
    ROOM ||--o{ RESERVATION : ""
    MEMBER ||--o{ RESERVATION : ""
    RESERVATION ||--o| REVIEW : ""
    MEMBER ||--o{ ACCOM_LIKE : ""
    ACCOMMODATION ||--o{ ACCOM_LIKE : ""
    TOUR_ATTRACTION ||--o{ TOUR_IMAGE : ""
    TOUR_ATTRACTION ||--o{ TOUR_LIKE : ""
    MEMBER ||--o{ TOUR_LIKE : ""
```

전체 컬럼과 제약 조건은 [schema.sql](src/test/resources/schema.sql)에 있습니다.

---

## 🚀 로컬 실행

필요한 것: JDK 21, Node.js, Docker

1. **설정 파일:** 예시 파일을 복사합니다. 실행에는 `spring.datasource.password`(직접 정한 앱 계정 비밀번호)와 `jwt.secret`(`openssl rand -base64 48`로 생성)이 꼭 필요합니다. 나머지 키는 해당 기능을 쓸 때 채웁니다.

```bash
cp src/main/resources/application-secret.properties.example src/main/resources/application-secret.properties
```

```bash
cp WebContent/hoteol-booking-app/.env.example WebContent/hoteol-booking-app/.env
```

2. **DB와 Redis 실행:** DB를 처음 만들 때는 관리자 비밀번호와 앱 계정 비밀번호를 환경변수로 넘깁니다. `APP_USER_PASSWORD`는 설정 파일의 `spring.datasource.password`와 같아야 합니다.

```bash
export ORACLE_PASSWORD='관리자비밀번호' APP_USER_PASSWORD='앱계정비밀번호'
```

```bash
docker compose up -d
```

`docker logs -f oracle21c`에 `DATABASE IS READY TO USE!`가 나올 때까지 기다립니다.

3. **스키마와 권한 데이터 생성 (최초 1회):** 2번과 같은 터미널에서 실행합니다.

```bash
docker exec -i oracle21c sqlplus -s -L "host/\"$APP_USER_PASSWORD\"@//localhost:1521/XEPDB1" < src/test/resources/schema.sql
```

```bash
grep 'INTO ROLES' src/test/resources/seed.sql | docker exec -i oracle21c sqlplus -s -L "host/\"$APP_USER_PASSWORD\"@//localhost:1521/XEPDB1"
```

이미 만들어 둔 DB를 계속 쓴다면 위 스키마를 다시 실행하지 말고, [docs/sql](docs/sql)의 변경 파일을 번호 순으로 실행합니다. `spring.jpa.hibernate.ddl-auto=validate`라서 컬럼을 추가하는 변경(001, 002)은 앱 배포 전에 먼저 실행해야 합니다. 004(메일 아웃박스 테이블)는 없어도 앱이 시작되지만 서버가 꺼지면 메일 재시도가 사라지므로 함께 실행하는 것을 권장합니다.

4. **실행:** `http://localhost:8080`으로 접속합니다.

```bash
npm install --prefix WebContent/hoteol-booking-app
```

```bash
./gradlew bootRun --args='--spring.data.redis.port=6380'
```

숙소·관광지 데이터는 저장소에 포함돼 있지 않아, 위 절차로 만든 DB는 비어 있습니다. 숙소를 적재한 뒤 `./gradlew fillOverview`를 실행하면 빈 소개글을 TourAPI로 채웁니다.

---

## 👥 팀과 역할

팀 프로젝트 기간의 담당 업무입니다.

| 이름 | 포지션 | 담당 업무 | GitHub |
| :--- | :--- | :--- | :--- |
| **조문희**<br>(Team Leader) | **Backend Core & DB** | **[Database & Infrastructure]**<br>- Oracle Cloud (OCI) Autonomous Database 연동 및 데이터베이스 스키마(ERD) 설계<br>- Redis(Redisson) 기반 분산 락을 활용한 다중 예약 동시성 제어 및 숙소-관광지 거리 계산 최적화<br>- 숙소 데이터 벌크 삭제(Bulk Delete) 쿼리 성능 개선<br><br>**[Backend & Security]**<br>- 카카오 OAuth2 간편 로그인 및 JWT(Access/Refresh) 기반 인증 시스템 구현<br>- 이메일 인증 기반 비밀번호 재설정 로직 및 시크릿 환경 변수 관리<br>- 호스트 및 예약 관리를 위한 핵심 REST API 설계<br><br>**[AI & Payment 연동]**<br>- OpenAI 챗봇 기능 연동<br>- 토스페이먼츠 가상결제 시스템 연동 | [munhee777](https://github.com/munhee777) |
| **박성진**<br>(FE Lead & DevOps) | **Frontend Lead & CI/CD** | **[Frontend Architecture & Core]**<br>- React·TypeScript 기반 프론트엔드 아키텍처 설계 및 UI/UX 개발 총괄<br>- 다중 조건 숙소 검색·필터링 최적화 및 숙소 상세·예약 내역·회원 계정 도메인 구축<br>- 사용자 권한(RBAC) 및 호스트 상태 기반 동적 라우팅·접근 제어 구현<br><br>**[Service & External API]**<br>- 카카오맵 API 기반 위치 시각화 및 라우팅 간 지도 상태(State) 보존 처리<br>- 실시간 제주 날씨 API 연동 및 위시리스트·리뷰 도메인 구축<br>- 관리자 실시간 알림 시스템 및 예약 확정 SMTP 이메일 발송 자동화<br><br>**[DevOps & Security]**<br>- 프로젝트 초기 개발 환경 세팅 및 Git 브랜치 전략 수립·형상 관리 총괄<br>- GitHub Actions 기반 CI/CD 자동화 배포 파이프라인 구축<br>- API 봇(Bot) 방어 정책 수립 및 민감정보(Secret) 보안 분리 | [PSJ-creator](https://github.com/PSJ-creator) |
| **공통** | **Backend & Architecture** | 도메인별(숙소·예약·회원·리뷰·위시리스트) 백엔드 로직과 CRUD API 공동 개발, 데이터 바인딩·통합 테스트·트러블슈팅 | - |

---

## 📁 발표 자료와 데이터 출처

- 발표 자료와 제안서: [docs](docs/README.md)
- 숙소·관광지 데이터: [한국관광공사 TourAPI](https://api.visitkorea.or.kr/)
