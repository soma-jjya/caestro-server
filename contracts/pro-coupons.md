# Pro 보상 이용권

서비스 장애 보상 등으로 무료 제공하는 7일권, 1개월권, 3개월권, 6개월권이다. 스토어의 자동 갱신 상품, 환불 또는 구독 연장 API와 독립적으로 동작한다. 등록만으로 사용 기간이 시작되지 않는다.

## 운영

- 관리자 페이지는 `/admin/coupons`다. 운영자 세션을 거쳐 기존 스튜디오 인증으로 `/catalog/studio/coupons`에 요청한다. 앱에는 관리자 키가 없다.
- POST는 이름 `label`, `code`(영문 대문자·숫자·하이픈 6~32자), `period`(weekly, monthly, quarterly, half_yearly), 최대 등록 인원 `capacity`(1~100000), `opensAt`(생략 시 즉시), `closesAt`을 받는다. 입력 화면은 한국 시각, API는 ISO 8601 UTC다. 시작 시각부터 마감 직전까지 등록할 수 있다.
- GET은 등록 수 `claimed`와 사용 시작 수 `activated`를 포함한다. PUT /{id}의 `enabled`와 `capacity`는 새 등록만 제한한다. 정원은 기존 등록 인원 미만으로 줄일 수 없다. 중지·마감 뒤에도 이미 받은 이용권은 남는다.
- 이 코드는 App Store Connect 또는 Play Console 프로모션 코드로 자동 발행되지 않는다. Android와 내부 iOS 디버그 빌드가 자체 코드를 등록한다. App Store 배포 빌드의 코드 입력은 StoreKit으로 처리하고, 계정에 이미 보관된 이용권은 서버에서 조회한다.

### 등록 테스트

관리자 화면의 등록 테스트는 `POST /catalog/studio/coupons/check`로 코드를 보낸다. 임시 사용자로 실제 등록과 중복 등록, 보관함, 활성화, 자동 갱신 해제 상태와 Pro 권한을 확인한 후 같은 DB 트랜잭션을 롤백한다. 테스트용 계정이나 이용권을 저장하지 않는다. 마감된 쿠폰과 중지된 쿠폰은 실제 등록과 동일하게 거절한다.

## 앱

출시 앱은 구독 응답에서 `couponWalletAvailable: true`를 확인한 계정에만 이용권 보관함을 표시한다. 이 필드가 없는 구버전 서버에서는 보관함 API를 호출하지 않는다. App Store 코드 사용은 이 필드와 관계없이 유지한다.

소셜 로그인한 계정의 토큰으로 호출한다. 시간 값은 Unix 밀리초다.

| 요청 | 동작 |
| --- | --- |
| POST /subscriptions/coupons | JSON 본문에 code를 담아 등록한다. 같은 계정과 코드로 재요청하면 기존 이용권을 돌려준다. 5분에 10회까지 허용한다. |
| GET /subscriptions/coupons | id, label, period, claimedAt, usedAt, expiresAt을 최신 등록 순으로 반환한다. |
| POST /subscriptions/coupons/{id}/activate | 본인 이용권을 확인하고 사용을 시작한다. 중복 요청은 기존 결과를 돌려준다. |

사용 전인 이용권에는 보관 만료일이 없다. 활성 Pro가 있으면 해지 예약 상태라도 기존 기간이 끝난 후에 사용할 수 있다. 사용 시 한국 시간 기준 7일 또는 달력상 1·3·6개월을 부여한다. 만료되는 달에 같은 일자가 없다면 그 달의 마지막 날에 끝난다. GET /subscriptions/me는 store=COUPON, autoRenewing=false를 반환한다. 구형 앱은 이 값을 인식하지 못할 수 있다.

## 적용과 확인

1. OCI 배포는 매번 subscriptions.store의 VARCHAR 타입과 CHECK 허용 목록을 확인한다. 기존 세 값(GOOGLE_PLAY, APP_STORE, MANUAL)만 허용된 운영 DB에는 백업 후 COUPON을 추가한다. 기존과 다른 제약이 있으면 중단한다. 쿠폰 테이블이 없으면 [스키마](sql/pro-coupons.sql)를 적용한다.
2. 서버를 먼저 반영하고 관리자와 앱을 순서대로 배포한다. 기존 구독이 활성이라면 이용권 사용을 보류하도록 안내한다. 첫 쿠폰 발급 전 신버전의 보관함과 계정 전환을 확인한다.
3. 장애가 생기면 신규 등록을 중지한다. 기존 이용권과 구독 기록을 보존한다. COUPON 행을 읽을 수 없는 구버전 서버로 되돌릴 때는 enum 호환성을 먼저 확보한다.

테스트는 CI용 빈 MySQL과 Redis에서 `SPRING_PROFILES_ACTIVE=ci ./gradlew test --tests 'com.caestro.server.domain.subscription.*'`로 실행한다. CI 프로필은 테이블을 재생성하므로 운영 DB에 연결하지 않는다.
