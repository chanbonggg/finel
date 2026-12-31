# Finel 공용 프록시 적용 가이드

이 디렉터리는 운영 반영 제안이다. 저장소 파일 변경만으로 운영 설정이 바뀌지 않는다.

## 구성 및 영향 범위

- 운영 앱은 `/srv/stacks/finel/docker-compose.yml`과 `/srv/ops/finel/override.yaml`을 병합한다. override는 번들 Nginx를 제외하고 기존 외부 볼륨과 `finel-proxy`를 사용한다. PostgreSQL은 내부망 `finel-db`에만 연결한다. 백엔드만 앱 계층과 DB 계층을 모두 사용한다.
- `finel.conf`는 `/srv/ops/proxy/conf.d/finel.conf`에 대응하는 단일 server 블록이다. 기존 공용 http 설정의 Docker DNS resolver와 `$connection_upgrade` map을 사용한다. 기존 default_server와 healthz를 유지한다. 공용 프록시에는 callops와 chanvoca도 있어 reload 시 전체 설정을 다시 읽는다.
- Nginx는 실측한 터널 피어 `172.22.0.1`에서만 CF-Connecting-IP를 수용한다. 게이트웨이 경로는 터널만 접근하도록 제한해야 한다. 일반 호스트 요청도 같은 게이트웨이로 보인다면 주소만으로 터널을 식별할 수 없다.
- 두 전달 헤더는 Nginx가 확정한 단일 주소로 덮어쓴다. Spring의 `172.22.0.0/16` 설정은 **해당 대역의 모든 피어**를 신뢰한다. 프론트엔드도 같은 망에 있으므로 연결 주체를 관리한다. 프록시 주소를 안정적으로 고정할 수 있으면 /32로 좁힌다.
- CSP는 Report-Only다. 지도 iframe, Cloudinary 이미지, 인라인 스크립트를 허용한다. `/_csp-report`는 본문을 저장하지 않고 204를 반환한다. HSTS는 외부 HTTPS 전용 구성을 전제로 한다.

## 적용 순서

**공용 프록시 설정 적용 → Cloudflare Tunnel에 admin.finel.co.kr 공개 호스트명 추가 및 DNS 확인 → 앱 배포 → 검증** 순서를 지킨다. Tunnel과 DNS 준비 전에 앱을 배포하면 기존 관리자 주소가 404가 되어 관리자 접근이 끊긴다.

### 1. 공용 프록시에 검색 제외 헤더 적용

운영 변경 승인 후 앱 작업트리가 깨끗한 master이고 현재 HEAD가 운영 버전인지 확인한다. 기존 환경 파일과 override는 접근 제한된 위치에 백업한다. 공용 프록시의 다른 미반영 변경, 터널 peer, realip 모듈, 공용 map과 resolver를 확인한다. 신뢰 IP가 달라졌다면 먼저 수정한다.

아래 단계는 같은 Bash 세션에서 진행한다. 기존 커밋과 실행 중인 앱 이미지 ID를 **병합 전에** 기록하고 이미지에 복구 태그를 붙인다. 출력된 `backup` 경로를 보관한다.

```sh
set -eu
umask 077
stamp=$(date +%Y%m%d-%H%M%S)
state="${XDG_STATE_HOME:-$HOME/.local/state}/server-ops"
mkdir -p "$state"
backup=$(mktemp -d "$state/finel-before-$stamp-XXXXXX")
printf 'backup=%s\n' "$backup"
git -C /srv/stacks/finel rev-parse HEAD > "$backup/previous-commit.txt"
cp /srv/ops/proxy/conf.d/finel.conf "$backup/finel.conf"
for service in finel-frontend finel-backend; do
  container=$(/srv/ops/bin/compose finel ps -q "$service")
  image=$(docker inspect --format '{{.Image}}' "${container:?}")
  tag="finel-$service:rollback-$stamp"
  docker image tag "$image" "$tag"
  printf '%s %s %s\n' "$service" "$image" "$tag" >> "$backup/rollback-images.txt"
done
```

앱 작업트리는 아직 이전 버전이다. 배포 대상인 `origin/master`에서 공용 프록시 설정을 먼저 가져온다. 아래 명령으로 가져온 파일을 검토하고 `$finel_robots_tag` map과 관리자 `server_name`을 확인한다.

```sh
git -C /srv/stacks/finel fetch
git -C /srv/stacks/finel rev-parse origin/master > "$backup/target-commit.txt"
git -C /srv/stacks/finel show origin/master:deploy/ops/finel.conf > "$backup/finel.conf.new"
```

검토한 파일을 기존 권한을 유지해 반영한다. 표준 도구는 구성·네트워크·볼륨 사전 검사 후 복구 기록을 남긴다. 프록시는 별도 컨테이너에서 `nginx -t` 성공 후 적용하고 reload한다. 프록시와 앱 모두 `up -d --no-build --pull never --wait --wait-timeout 180`을 사용하고 상태와 HTTP 응답을 확인한다.

```sh
cp "$backup/finel.conf.new" /srv/ops/proxy/conf.d/finel.conf
/srv/ops/bin/deploy proxy
curl -sSI -H 'Host: admin.finel.co.kr' http://localhost:8081/healthz
```

### 2. Tunnel 공개 호스트명 추가 및 DNS 확인

로컬 응답에서 `X-Robots-Tag: noindex, nofollow`를 확인한 뒤 Cloudflare Zero Trust → Tunnel → Public Hostname에서 `admin.finel.co.kr`을 `http://localhost:8081`로 연결한다. 원래 Host를 유지한다. DNS가 전파되고 외부 HTTPS 요청이 200과 같은 검색 제외 헤더를 반환해야 다음 단계로 진행한다.

```sh
curl -sSI https://admin.finel.co.kr/healthz
```

### 3. 앱 배포

`/srv/secrets/finel/finel.env`에 `ADMIN_HOST=admin.finel.co.kr`을 추가한다. `PUBLIC_SITE_URL`은 www HTTPS origin으로 유지하고 `AUTH_COOKIE_DOMAIN`은 비워 둔다. 호스트를 바꾸면 Nginx의 map과 server_name도 맞춘다. 기존 볼륨과 Flyway 비활성화를 확인한다. DB 네트워크 변경 시 일시적인 연결 중단이 가능하다. 볼륨 삭제, DB 초기화, 마이그레이션은 하지 않는다.

1단계에서 검토한 커밋으로만 fast-forward한다. 표준 도구가 앱 이미지를 빌드하고 배포 후 www의 `/`와 `/api/products`를 확인한다. 전체 Compose 설정은 비밀값을 포함할 수 있어 사전 확인에는 `config -q`를 사용한다.

```sh
git -C /srv/stacks/finel merge --ff-only "$(cat "$backup/target-commit.txt")"
cd /srv/stacks/finel
docker compose --env-file /srv/secrets/finel/finel.env -f docker-compose.yml -f /srv/ops/finel/override.yaml config -q
/srv/ops/bin/deploy finel
```

각 배포에서 출력한 `Recovery record` 경로를 보관한다. 앱 기록은 `${XDG_STATE_HOME:-$HOME/.local/state}/server-ops/finel-<timestamp>-<suffix>/`에 생긴다. 이때 `git-commit.txt`는 병합 **후** HEAD이고 `previous-images.txt`는 적용 **전** 컨테이너의 서비스명·이미지 ID·이름이다. 사전 검사에서 중단되면 기록이 없을 수 있다.

저장소에서 병합 구성을 사전 검사할 때는 예시 환경으로 `docker compose --env-file .env.production.example -f docker-compose.yml -f deploy/ops/override.yaml config -q`를 실행한다.

### 4. 검증

```sh
curl -sSI https://www.finel.co.kr/about | grep -Ei '^(HTTP/|content-security-policy-report-only:|strict-transport-security:|x-content-type-options:|permissions-policy:|referrer-policy:)'
curl -sS -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/healthz
curl -sS -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/internal/revalidate
curl -sS -X POST -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/_csp-report
```

healthz 200, 내부 경로 403, 보고 경로 204와 지도 표시를 확인한다. 별도 테스트 환경에서 서로 다른 방문자의 제한 카운터 분리를 확인한다. 공용 프록시의 다른 서비스도 기존 상태인지 점검한다.

관리자 `/login`과 로그인 후 `/`, CSRF 요청, 로그아웃을 확인한다. 기존 www 쿠키는 공유되지 않으므로 다시 로그인한다. 관리자 응답의 `X-Robots-Tag: noindex, nofollow`, robots 전체 차단, sitemap 404, www의 `/chanyoung` 및 `/chanyoung/login` 404를 확인한다.

관리자 HTML의 `Cache-Control: private, no-store`를 확인한다. 아래 검사는 배포된 프론트의 `.next/BUILD_ID` 값을 `BUILD_ID`에 지정하고 실행한다. 두 호스트 모두 최종 404여야 한다. 내부 경로의 직접 요청은 위 검사처럼 403이다.

```sh
BUILD_ID=$(docker exec finel-finel-frontend-1 cat /app/.next/BUILD_ID)
for host in www.finel.co.kr admin.finel.co.kr; do
  for prefix in /_next/data /%5Fnext/data /_NEXT/data /_next/%64ata //_next/data '/_next\data'; do
    curl --path-as-is -sSL -o /dev/null -w '%{http_code}\n' "https://$host$prefix/${BUILD_ID:?}/chanyoung.json"
  done
  curl -sS -X POST -o /dev/null -w '%{http_code}\n' "https://$host/_next/data/${BUILD_ID:?}/internal/revalidate.json"
done
```

## 롤백

앱 갱신을 시작했다면 `backup`을 1단계 경로로, `record`를 이번 **finel** 배포의 `Recovery record` 경로로 지정한다. 기록이 있으면 `previous-images.txt`의 두 앱 이미지 ID를 `rollback-images.txt`와 대조한다. 배포 대상이 일치하지 않거나 후속 배포·로컬 변경이 있으면 중단하고 복구 대상을 재확인한다.

```sh
cat "${backup:?}/rollback-images.txt"
cat "${record:?}/previous-images.txt"
git -C /srv/stacks/finel status --short
```

환경 파일과 override를 이전 값으로 복원하고 기존 볼륨을 유지한다. 병합 전 커밋으로 소스와 Compose를 되돌린 뒤 표준 도구로 다시 빌드·배포한다. 사전 검사 실패로 기록이 없으면 1단계 백업과 실제 앱 상태를 확인한 뒤 진행한다.

```sh
previous=$(cat "${backup:?}/previous-commit.txt") &&
git -C /srv/stacks/finel reset --keep "${previous:?}" &&
/srv/ops/bin/deploy finel
```

앱 갱신 전 중단했다면 앱 복구 단계는 건너뛴다. www의 `/chanyoung/login`과 로그인 후 목록 접근을 확인하고 이번에 추가한 Tunnel 호스트명을 제거한다. 이전 프록시 설정을 복원한 뒤 공개 사이트와 다른 서비스 상태를 확인한다.

```sh
cp "${backup:?}/finel.conf" /srv/ops/proxy/conf.d/finel.conf &&
/srv/ops/bin/deploy proxy
```
