# Config 패키지 작업 가이드

## 책임

`config`은 Security, CORS, JPA, profile별 skeleton repository, 공개 요청 rate limit을 소유한다. 개별 도메인의 HTTP 정책이나 DB 쿼리를 넣지 않는다.

## 고정 보안 규칙

- 인증은 `auth_token` HttpOnly HS256 JWT cookie다. `JWT_SECRET`은 UTF-8 32바이트 이상이며 토큰/secret을 로그에 남기지 않는다.
- 쿠키 JWT 인증 필터를 CsrfFilter 앞에 직접 등록한다. 쿠키 인증에 Resource Server의 Bearer CSRF 자동 면제를 적용하지 않는다. 보호 경로에서 잘못된 JWT는 401, JWT가 없거나 유효한 변경 요청의 CSRF 실패는 403 CSRF_INVALID다.
- 로그인과 관리자 POST·PUT·PATCH·DELETE는 CSRF 쿠키와 헤더가 일치해야 한다. 공개 `POST /api/inquiries`만 변경 요청에서 제외한다. GET·OPTIONS는 CSRF 검사를 하지 않는다.
- CORS의 credential 허용 시 wildcard origin을 사용하지 않는다. cookie의 Secure/domain/SameSite 설정은 auth 패키지 계약과 일치시킨다.
- 요청 캐시를 비활성화하고 세션 정책을 STATELESS로 유지한다. 인증 상태는 요청 범위에서만 사용한다. JWT 재검증 때 CSRF 쿠키를 삭제하지 않도록 CSRF 세션 인증 전략은 NullAuthenticatedSessionStrategy를 유지한다. 200·401·403 응답에 HttpSession 생성과 JSESSIONID 발급이 없는지 확인한다.
- 공개 경로와 `/actuator/health`에서는 인증 쿠키를 해석하지 않는다. 보호 경로의 잘못된 JWT는 401이다. 제품 조회의 `includeHidden`이 중복되면 첫 값으로 인증과 조회 여부를 일치시킨다.
- rate limit은 `TRUSTED_PROXY_CIDRS`가 비었거나 peer가 범위 밖이면 `remoteAddr`만 사용한다. 신뢰 peer는 CF-Connecting-IP를 우선하고 없을 때만 단일 XFF를 허용한다. /0 및 잘못된 CIDR은 기동 시 거부한다. 로그인 5회/분, 문의 3회/10분 기본값을 유지한다.
- 속도 제한은 PathPatternRequestMatcher로 경로를 판정하고 규칙의 고정 경로를 키로 사용한다. IPv4와 IPv4-mapped IPv6는 IPv4 주소별, IPv6는 /64별로 집계한다. 10,000개 상한에서 만료된 카운터만 정리하고 자리가 없으면 신규 키에 429를 반환한다. 거부 경고는 필터당 분당 최대 1회로 제한한다.

## Profile 및 검증

- `local`은 DB 없는 skeleton 기동 전용이다. 운영/devdb의 JPA validate·JWT fail-fast·Flyway 정책을 약화하지 않는다.
- 공유 MockMvc 컨텍스트의 CSRF 저장소를 바꾸는 `csrf()` 후처리기를 피하고 실제 발급 API의 쿠키와 헤더로 검증한다.
- Security 통합 테스트로 401, CSRF 403, CORS credential, rate-limit 경계를 확인한다.
