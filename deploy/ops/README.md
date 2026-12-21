# Finel 공용 프록시 적용 가이드

이 디렉터리는 운영 반영 제안이다. 저장소 파일 변경만으로 운영 설정이 바뀌지 않는다.

## 구성 및 영향 범위

- 운영 앱은 `/srv/stacks/finel/docker-compose.yml`과 `/srv/ops/finel/override.yaml`을 병합한다. override는 번들 Nginx를 제외하고 기존 외부 볼륨과 `finel-proxy`를 사용한다. PostgreSQL은 내부망 `finel-db`에만 연결한다. 백엔드만 앱 계층과 DB 계층을 모두 사용한다.
- `finel.conf`는 `/srv/ops/proxy/conf.d/finel.conf`에 대응하는 단일 server 블록이다. 기존 공용 http 설정의 Docker DNS resolver와 `$connection_upgrade` map을 사용한다. 기존 default_server와 healthz를 유지한다. 공용 프록시에는 callops와 chanvoca도 있어 reload 시 전체 설정을 다시 읽는다.
- Nginx는 실측한 터널 피어 `172.22.0.1`에서만 CF-Connecting-IP를 수용한다. 게이트웨이 경로는 터널만 접근하도록 제한해야 한다. 일반 호스트 요청도 같은 게이트웨이로 보인다면 주소만으로 터널을 식별할 수 없다.
- 두 전달 헤더는 Nginx가 확정한 단일 주소로 덮어쓴다. Spring의 `172.22.0.0/16` 설정은 **해당 대역의 모든 피어**를 신뢰한다. 프론트엔드도 같은 망에 있으므로 연결 주체를 관리한다. 프록시 주소를 안정적으로 고정할 수 있으면 /32로 좁힌다.
- CSP는 Report-Only다. 지도 iframe, Cloudinary 이미지, 인라인 스크립트를 허용한다. `/_csp-report`는 본문을 저장하지 않고 204를 반환한다. HSTS는 외부 HTTPS 전용 구성을 전제로 한다.

## 적용 순서

1. 운영 변경 승인 후 기존 앱 버전, Compose, override, Finel server 파일을 접근 제한된 위치에 백업한다. 공용 프록시에 다른 미반영 변경이 없는지 확인한다. 아래 명령은 운영자가 실행할 검증 예시다.
2. 기존 프로젝트 이름·환경 파일·외부 볼륨을 유지한다. 네트워크 게이트웨이와 터널의 실제 peer, realip 모듈, 공용 map과 resolver를 확인한다. IP가 달라졌다면 신뢰 범위를 먼저 수정한다.

```sh
docker network inspect finel-proxy --format '{{json .IPAM.Config}}'
docker volume inspect finel_finel-postgres-18-data --format '{{.Name}}'
docker exec proxy-nginx-1 nginx -V 2>&1 | grep -- --with-http_realip_module
docker exec proxy-nginx-1 nginx -t
```

3. 새 앱 Compose와 제안 override를 함께 검증한다. 저장소에서는 아래처럼 예시 환경 파일을 사용한다. 운영에서는 기존 환경 파일로 `config -q`를 다시 실행한다. 전체 config 출력에 비밀값이 포함될 수 있다.

```sh
docker compose --env-file .env.production.example -f docker-compose.yml -f deploy/ops/override.yaml config -q
```

4. 공용 프록시의 Finel 설정만 교체한다. 기존 백엔드가 전달 헤더를 신뢰하기 전에 프록시가 두 헤더를 덮어쓰도록 먼저 적용한다. 전체 문법 검사가 실패하면 reload하지 않는다. 성공하면 재시작 없이 graceful reload한다.

```sh
docker exec proxy-nginx-1 nginx -t && docker exec proxy-nginx-1 nginx -s reload
```

5. 승인된 점검 시간에 앱 복사본과 override를 반영한다. DB 네트워크 변경으로 컨테이너 재생성 및 일시적인 연결 중단이 가능하다. 기존 볼륨과 Flyway 비활성화를 확인한 뒤 기존 배포 절차로 앱을 갱신한다. 볼륨 삭제, 신규 DB 초기화, 마이그레이션은 하지 않는다.

```sh
cd /srv/stacks/finel
docker compose -f docker-compose.yml -f /srv/ops/finel/override.yaml config -q
docker compose -f docker-compose.yml -f /srv/ops/finel/override.yaml ps
```

## 검증 및 롤백

```sh
curl -sSI https://www.finel.co.kr/about | grep -Ei '^(HTTP/|content-security-policy-report-only:|strict-transport-security:|x-content-type-options:|permissions-policy:|referrer-policy:)'
curl -sS -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/healthz
curl -sS -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/internal/revalidate
curl -sS -X POST -o /dev/null -w '%{http_code}\n' https://www.finel.co.kr/_csp-report
```

healthz 200, 내부 경로 403, 보고 경로 204와 지도 표시를 확인한다. 별도 테스트 환경에서 서로 다른 방문자의 제한 카운터 분리를 확인한다. 공용 프록시의 다른 서비스도 기존 상태인지 점검한다.

장애 시 앱과 override를 이전 호환 조합으로 먼저 되돌려 전달 헤더 신뢰를 해제한다. 이전 볼륨을 그대로 유지한다. Finel server 파일을 복원하고 전체 `nginx -t` 성공 후에만 위 reload 명령을 실행한다. 프록시만 먼저 복구해야 한다면 백엔드의 `TRUSTED_PROXY_CIDRS`를 비운 상태로 적용한 후 진행한다. 복구 후 동일한 검증을 반복한다.
