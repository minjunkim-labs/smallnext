# 사용자용 서버의 AI OFF 배포

[#158](https://github.com/minjunkim-labs/smallnext/issues/158)의 배포 runbook이다.
단일 Linux 서버에서 Docker Compose와 Caddy를 사용한다. DB·익명 인증은 Supabase Free로 통합한다.
서버는 Supabase DB에 PostgreSQL로 직접 연결한다. Data API는 OFF, 자동 RLS는 ON으로 유지한다.
서버 공급자는 사람이 선택한다. 레지스트리와 CI 자동 배포는 사용하지 않는다.

1~7단계는 서버 AI를 켜지 않는다. `USER_SERVER_AI`에 `1`을 넣지 않는다. 켜는 절차는 [서버 AI를 켠다](#서버-ai를-켠다)에 있다.
제공사 API 키 생성·모델 API 접근 확인·단가·예산 설정·AI 활성화·유료 smoke는 [#242](https://github.com/minjunkim-labs/smallnext/issues/242)의 별도 승인 범위다. 실제 품질·비용·지연의 출시 검증은 [#47](https://github.com/minjunkim-labs/smallnext/issues/47)에서 병행한다.
Supabase 프로젝트 생성·연결은 [#168](https://github.com/minjunkim-labs/smallnext/issues/168)에서 별도로 확인했다.
[#162](https://github.com/minjunkim-labs/smallnext/issues/162)의 전체 wizard 실행과 [#164](https://github.com/minjunkim-labs/smallnext/issues/164)의 실제 서버 실행은 보류한다.
아래 절차는 해당 실행을 승인한 뒤에 따른다. 로컬 연결의 확인 범위는 [서버 AI](SERVER_AI.md#supabase-free-연결-확인과-남은-조건)를 따른다.

## 베타 계정을 준비한다

[#241](https://github.com/minjunkim-labs/smallnext/issues/241)의 Apple·Anthropic·도메인·Turnstile 준비는 별도 wizard가 안내한다.

```sh
scripts/prepare_beta_accounts.sh
```

wizard는 계정 생성·결제·구매를 대신하지 않는다. wizard 자체는 처리방침 URL만 Git 밖 `Local.Release.xcconfig`에 기록한다. 서버 단계에서 실행하는 아래 준비 wizard는 자기 값을 같은 파일에 기록한다.
이 wizard의 실행은 아래 #162·#164 실행 승인과 별개다. 서버 단계는 아래 준비 wizard로 넘긴다.
wizard는 #241의 Console 결제 수단 등록과 월 지출 한도 100 USD(소유자가 2026-12-23에 #237의 40 USD에서 변경) 설정을 안내한다. 서버 예산 값과 제공사 API 키 생성은 위의 별도 승인 범위를 따른다.
Turnstile 위젯은 wizard의 안내에 따라 사람이 만든다. Supabase CAPTCHA와 iOS·Android CAPTCHA 값은 켜지 않는다. [CAPTCHA 조건](#captcha와-접근-제한의-배포-전-조건)을 따른다.

## 1. 준비 wizard를 실행한다

값을 숨길 수 있는 로컬 대화형 터미널에서 실행한다. 파이프와 실행 로그 수집을 사용하지 않는다.

```sh
python3 scripts/prepare_production.py
```

wizard는 Linux·방화벽 80/443, DNS, Supabase PostgreSQL·백업 조건, Anonymous 인증, DB 권한 순서로 안내한다.
wizard는 서버를 배포하거나 계정을 생성하지 않는다.
Supabase Free에는 자동 백업이 없다. 이전의 공급자 최소 자동 백업 조건을 충족했다고 처리하지 않는다.
[#170](https://github.com/minjunkim-labs/smallnext/issues/170)에서 예산 데이터만 12시간마다 암호화해 최대 7일 보관하는 조건을 확정했다.
RPO·RTO 목표는 각각 24시간이다. 목표의 확정은 실제 달성 검증과 다르다.
익명 계정과 세션은 백업하지 않는다. 계정을 유실하면 재생성하고 허용 UID를 다시 등록한다.
목표·진행 상태는 기기에 유지한다. Mac의 Git 밖 폴더에서 최초 검증을 수행한다.
실제 서버의 자동 백업 등록은 #164까지 보류한다. [공급자 백업 조건](https://supabase.com/docs/guides/platform/backups)을 확인한다.

다음 파일을 권한 `0600`으로 저장한다. 실제 파일은 Git에서 제외한다.

| 파일 | 용도 |
| --- | --- |
| `infra/production/.env.production` | `smallnext_api` capability를 가진 runtime LOGIN 연결 |
| `infra/production/.env.migration` | schema owner 연결. migrate 서비스에만 제공 |
| `infra/production/.env.backup` | `smallnext_backup` capability를 가진 읽기 전용 LOGIN 연결 |
| `apps/ios/Config/Local.Release.xcconfig` | 운영용 iOS 공개 client 설정 |

예시는 [서버 환경 파일](../infra/production/.env.production.example)과 [iOS 설정](../apps/ios/Config/Local.xcconfig.example)에 있다.
서버 환경 파일은 `docker compose --env-file`로만 읽는다. 셸에서 `source`하지 않는다.
이미 확인한 본인 익명 UID가 없으면 허용 목록을 비워 둔다. 서버 AI OFF 준비에는 UID가 필요하지 않다.
UID·키·토큰·환경 파일 내용을 채팅·Issue·로그에 붙이지 않는다.
#162에는 공급자 이름·지역·확정한 백업 조건·DB 권한과 미확인 범위만 기록한다.

## 2. 서버의 비밀 파일을 배치한다

서버에 Python 3.9 이상, Docker Engine, Docker Compose 2.24.4 이상과 systemd를 준비한다.
운영 계정은 Docker 실행 권한과 `/opt/smallnext`의 배포 파일을 쓸 권한이 필요하다.
SSH 접근과 파일 전송 권한은 로컬 운영 계정에서만 사용한다. CI에 넣지 않는다.
서버의 5432 포트를 공개하지 않는다. 관리형 DB의 TLS 접속 조건과 접근 제한을 확인한다.
최초 배포 전에 서버에서 `docker pull caddy:2-alpine`로 기존 프록시 이미지를 준비한다.

1. 서버에 `/opt/smallnext/infra/production`을 만든다.
2. 보호한 파일 전송 경로로 세 환경 파일을 같은 서버 경로에 배치한다. 운영 계정 소유와 권한 `0600`을 유지한다.
3. 공식 CA를 `tls/supabase-ca.crt`로 배치한다. DB URL에 `sslmode=verify-full&sslrootcert=/etc/smallnext/tls/supabase-ca.crt`를 지정한다. 서버 비밀번호를 앱에 넣지 않는다.
4. 운영용 LOGIN 역할·마이그레이션 권한·실행 권한을 #164 전에 사람이 검토한다. 관리용 DB 연결의 성공은 이 승인을 대신하지 않는다. 마이그레이션 0007과 0010의 owner는 `auth.users` 행 삭제 권한이 필요하다. 0010의 owner는 `auth.users`·`auth.sessions` 조회 권한과 RLS 우회(`BYPASSRLS`)도 필요하다.
5. DNS A/AAAA가 이 서버를 가리키는지 확인한다. Caddy가 80/443으로 인증서를 발급할 수 있게 한다.

마이그레이션 0004는 앱 테이블의 RLS를 켜고 client 역할의 테이블 접근과 인증 함수 실행을 차단한다.
마이그레이션 0005는 `smallnext_api`와 `smallnext_backup` NOLOGIN capability를 만든다.
runtime은 예산·사용 횟수·익명 운영 지표 CRUD와 `smallnext_session_active`·`smallnext_delete_anonymous_user`·`smallnext_purge_unused_anonymous_users` 실행만 허용한다. 뒤의 두 함수는 owner 권한으로 익명 Auth 계정을 지운다. backup은 예산의 명시한 네 열만 읽는다.
별도 LOGIN에는 해당 capability만 부여한다. owner·BYPASSRLS·앱 schema CREATE 권한을 부여하지 않는다.
API는 `API_AUTO_MIGRATE=0`으로 실행한다. 배포 스크립트가 별도 migrate 서비스로 먼저 마이그레이션한다.
Firebase 서비스 계정과 credential JSON mount는 사용하지 않는다.
`docker compose config`의 전체 출력에는 비밀 값이 포함될 수 있으므로 출력·게시하지 않는다.

## 3. 승인한 이미지 묶음을 준비한다

운영 구성과 이미지 변경은 되돌리기 어려움이다. 사람이 통합 PR의 최종 head와 영향 범위를 승인한다.
승인한 변경을 병합한 뒤 정확한 source SHA의 main CI를 확인한다.
[미공개 Draft CD](DRAFT_RELEASE.md)의 절차로 해당 source의 이미지 묶음을 만든다.
이 runbook은 새 Draft 생성 권한이나 실행 승인을 대신하지 않는다.

빈 로컬 디렉터리에 승인한 Draft의 세 asset만 내려받는다.

```sh
gh release download VERSION --repo minjunkim-labs/smallnext --dir EMPTY_DIRECTORY
DRAFT_VERSION=VERSION SOURCE_SHA=FULL_MAIN_SOURCE_SHA \
  python3 scripts/draft_release.py verify --directory EMPTY_DIRECTORY
```

`smallnext-api-image.tar.gz`, `metadata.json`, `SHA256SUMS`를 함께 보관한다.
Draft 버전·source SHA·GitHub asset digest·로컬 checksum의 대조 기준은 [Draft 다운로드 검증](DRAFT_RELEASE.md#다운로드-검증)을 따른다.
현재 월 삭제 바이너리를 포함한 승인 이미지인지 확인한다. 이전 이미지에는 바이너리가 없을 수 있다.
서버에서 이미지를 다시 빌드하지 않는다.

## 4. 이미지를 전송하고 배포한다

다음 명령의 대문자 항목을 승인한 값과 로컬 경로로 바꾼다. 비밀 값을 명령 인자에 넣지 않는다.

```sh
python3 scripts/deploy_production.py \
  --target ssh --ssh-host DEPLOY_USER@SERVER_HOST \
  --bundle /ABSOLUTE/EMPTY_DIRECTORY \
  --version VERSION --source-sha FULL_MAIN_SOURCE_SHA \
  --deploy-dir /opt/smallnext \
  --env-file /opt/smallnext/infra/production/.env.production \
  --migration-env-file /opt/smallnext/infra/production/.env.migration \
  --url https://API_DOMAIN
```

스크립트는 검증한 이미지 묶음과 필요한 Compose 파일을 전송한다.
서버의 기존 환경 파일은 전송하거나 출력하지 않는다.
묶음의 checksum·metadata와 적재한 이미지의 ID·source label을 대조한다.
Compose는 지정 이미지를 `--no-build --pull never`로 실행한다.
배포한 이미지 ID와 source SHA는 비밀 값 없는 `infra/production/.env.image`에 저장한다. 월 삭제도 이 이미지 ID를 사용한다.
스크립트가 서버 AI OFF 준비 범위를 벗어난 환경 설정을 거부하면 #242의 활성화 계획을 확인한다. 이 절차에서 설정을 켜지 않는다.

이전 Draft의 `smallnext-api:ci` 태그가 다른 이미지 ID를 가리키면 적재를 보류한다.
이 경우 현재 이미지 ID·`.env.image`·직전 묶음을 먼저 보존한다.
서버에서 충돌 태그를 별도의 보관 태그로 옮긴 뒤 충돌 태그만 해제한다. 이미지 ID나 보관 태그는 삭제하지 않는다.

```sh
docker image inspect smallnext-api:ci --format '{{.Id}}'
docker image tag smallnext-api:ci smallnext-api:retained-PREVIOUS_DIGEST_SUFFIX
docker image rm smallnext-api:ci
```

`PREVIOUS_DIGEST_SUFFIX`는 앞에서 확인한 기존 이미지 digest로 바꾼다. 보관 태그가 충돌하면 다른 새 이름을 사용한다.
`--force`를 사용하지 않는다. 보관을 확인한 뒤 같은 배포 명령을 다시 실행한다.

기동 뒤 `/health` 200, `/ready` 200, `POST /v1/suggestions`·`POST /v1/suggestion-reports`·`DELETE /v1/account` 404를 확인한다.
성공 출력에는 응답 코드만 남긴다. HTTP 본문·인증 토큰·환경 값은 출력하지 않는다.
실패하면 서버의 상태를 확인한다. 스크립트는 운영 DB나 데이터를 자동으로 되돌리지 않는다.

## 5. 월 삭제 일정을 등록한다

호스트의 `/etc/systemd/system/`에 다음 두 [일정 정의](../infra/production/systemd)를 배치한다.
작업 경로는 `/opt/smallnext`다. 다른 경로로 배포했다면 unit의 `WorkingDirectory`를 먼저 맞춘다.

```sh
sudo install -m 0644 infra/production/systemd/smallnext-purge-ai-budget.service /etc/systemd/system/
sudo install -m 0644 infra/production/systemd/smallnext-purge-ai-budget.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now smallnext-purge-ai-budget.timer
sudo systemctl start smallnext-purge-ai-budget.service
sudo systemctl status smallnext-purge-ai-budget.timer --no-pager
sudo journalctl -u smallnext-purge-ai-budget.service --no-pager -n 20
```

정의 파일은 승인한 저장소 checkout에서 가져온다. 실제 등록과 수동 실행 결과는 사람이 #164에 기록한다.
timer는 매월 1일 `00:01 UTC`에 실행한다. `Persistent=true`가 중단 중 놓친 실행을 다음 활성화 때 처리한다.
서비스는 기존 Compose `api`를 일회 실행한다. API 프로세스가 정지해 있어도 DB에 연결해 지난 UTC 월의 합계, 기한이 지난 운영 기록, 180일 동안 쓰지 않은 익명 계정을 삭제한다.
성공·실패는 호스트 journal의 고정 문구로 확인한다. 인증·제공사 호출은 없다.
실패를 텔레그램으로 받으려면 [예약 작업의 실패 알림](#예약-작업의-실패를-알린다)을 설치한다. 그 전의 실패는 journal에만 남는다.
API의 시작·매분 삭제와 익명 계정의 1시간 간격 삭제도 유지한다. 일정 등록만으로 실제 삭제 성공을 판정하지 않는다.

## 운영 지표를 조회한다

AI ON 운영 중에 `[FROM, TO)` UTC 날짜 범위의 익명 지표를 JSON으로 출력한다.

```sh
docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml run --rm --no-deps --pull never -T \
  api report-ai-metrics 2026-11-01 2026-11-15
```

최근 N분은 날짜 대신 `--recent N`(1~1440)으로 조회한다. `findings`에 긴급(`urgent`가 `true`)한 항목이 있으면 종료 코드 2로 끝난다. 긴급하지 않은 항목만 있으면 출력은 하고 0으로 끝난다. 날짜 조회는 `findings`가 있어도 0이다. 조회 실패는 두 방식 모두 1이다.

| 항목 | 내용 |
| --- | --- |
| `requests`, `outcomes`, `latency_ms`, `cost_micro_usd` | 요청 수, 결과별 수, 취소를 뺀 서버 처리 ms의 p50/p95/p99, 정산 비용 |
| `stages_ms` | 단계별 표본 수와 p50/p95/max. `other`는 전체에서 다섯 단계를 뺀 시간이고 대부분 비용 정산이다. 대기 뒤에 인증을 다시 확인한 시간은 대기가 아니라 인증에 더한다 |
| `failures` | 실패한 역할별·사유별 수. `none`은 역할과 무관한 실패다 |
| `tokens` | 역할별 입력·출력·thinking 토큰의 p50/p95/max |
| `cancelled` | 취소 수, 취소까지 걸린 ms의 p50, 그때 실행 중이던 역할 |
| `rejections` | 예약 전에 거절한 요청의 사유별 수 |
| `users`, `daily_users` | 고유 사용자 수, 한도 차단 수, 일별 사용자 수 |
| `budget` | 지금 UTC 월·일의 사용액과 설정한 상한. 조회 기간과 관계없다 |
| `findings` | 찾은 문제마다 코드·긴급 여부(`urgent`)·근거 숫자·기준·바꿀 것 |

`started` 결과는 조회 시점에 진행 중이거나 서버가 멈춰 끝나지 못한 요청이다. 예약을 DB에 확정하는 순간에 앱의 연결이 끊긴 요청도 `started`로 남을 수 있다. 사용자 수는 30일 보관 범위 안에서만 정확하다.
`--recent`의 요청은 그 시간 안에 시작했거나 끝난 요청이다. 사용자 수는 그 시간이 걸친 UTC 날짜 전체의 값이다.
거절 건수는 5분 단위로 합쳐 두므로 `--recent`에서는 `rejections_from`부터 센다. N분보다 1~6분 더 앞에서 시작하므로 연속 조회에서 경계의 건수가 두 번 나올 수 있다. 아직 DB에 더하지 않은 마지막 1분가량은 빠지고 다음 조회에 나온다.
`budget`의 사용액에는 진행 중인 예약과 취소로 남은 예약이 호출 상한 금액으로 들어 있다. 실제 비용보다 크다.
비용은 설정 단가로 계산한 값이다. Anthropic 청구액과 대조하기 전에는 실제 비용으로 보고하지 않는다.
지표를 기록할 때 기간·배포 이미지 source SHA·서버 지역·모델/effort·표본 수를 함께 남긴다.
거절 건수는 `rejections`로 센다. 인증 실패·예산 차단·동시 요청·처리 용량 초과가 난 시각은 API 컨테이너 로그의 `AI request rejected: <사유>` 고정 문구로 본다. 로그에는 UID·토큰·본문이 없다.
로그는 10 MB × 5로 회전하므로 오래된 줄은 밀려난다. 예약한 요청이 끝나면 `AI request finished` 한 줄에 지표 번호와 단계별 ms가 남는다.

## 병목을 찾는 순서

1. `report-ai-metrics --recent 60`을 실행한다. 더 긴 기간은 날짜 범위로 실행한다.
2. `findings`가 있으면 아래 표에서 코드를 찾아 하나만 바꾼다.
3. `findings`가 없는데 느리면 `stages_ms`에서 p95가 가장 큰 단계를 본다. 실패가 많으면 `failures`의 역할과 사유를 본다.
4. 한 건을 볼 때는 로그의 `AI request finished`에서 지표 번호와 단계별 ms를 확인한다.
5. 바꾼 뒤 같은 명령으로 전후 숫자를 비교하고 이미지 source SHA와 함께 기록한다.

비율과 p95는 표본이 5건 이상이고 해당 요청이 2건 이상일 때만 판정한다. 거절과 DB 실패는 2건부터 판정한다. 요청 하나로는 나오지 않는다. 예산 사용액과 차단 상태는 표본 수와 관계없다.
기준값은 `services/api/src/user_ai/report.rs`의 `threshold`에 모여 있다. 실제 트래픽으로 맞춘 값이 아니므로 베타 중에 조정한다.

긴급은 지금 고장 났거나 곧 서비스가 멈출 문제다. 긴급하지 않은 문제는 매일 조회할 때 보고 천천히 조정한다.

| 코드 | 긴급 | 기준 | 뜻 | 바꿀 것 |
| --- | --- | --- | --- | --- |
| `output_limit` | 예 | 요청의 10% | 출력 토큰 상한에서 답이 잘렸다 | `AI_MAX_OUTPUT_TOKENS`를 올리거나 추론 강도를 낮춘다. 상한을 올리면 예약 금액도 커진다 |
| `provider_timeout` | 예 | 요청의 10% | 호출 1회의 100초 또는 두 호출의 120초 안에 답이 오지 않았다 | `tokens`의 thinking과 output을 보고 추론 강도나 출력량을 줄인다 |
| `provider_rate_limited` | 예 | 요청의 10% | Anthropic 속도 한도에 걸렸다(429) | Console에서 사용 등급과 한도를 올린다 |
| `provider_overloaded` | 예 | 요청의 10% | Anthropic이 과부하다(529) | 상태 페이지를 확인하고 회복될 때까지 초대를 멈춘다 |
| `provider_errors` | 예 | 요청의 10% | 제공사 호출이 다른 이유로 실패했다 | `provider_rejected`면 API 키·잔액·요청 형식을, 그 밖이면 제공사 상태와 서버 네트워크를 본다 |
| `input_too_large` | 아니요 | 요청의 10% | 보낼 입력이 100,000 토큰을 넘을 수 있어 서버가 호출하지 않았다 | 역할이 `generate`면 앱이 보내는 자료를, `check`면 생성 답의 길이를 줄인다 |
| `invalid_output` | 아니요 | 요청의 10% | 모델 답이 정한 구조에 맞지 않는다 | `invalid_ai_decision` 로그의 역할·항목을 보고 지침이나 schema를 고친다 |
| `model_refused` | 아니요 | 요청의 10% | 모델이 안전 정책으로 답을 거절했다 | `failures`에서 역할을 보고 그 역할의 지침을 확인한다 |
| `slow_total` | 아니요 | 수용된 요청의 p95 30초 | [#47의 허용 응답 시간](https://github.com/minjunkim-labs/smallnext/issues/47#issuecomment-6100353588)(p90 30초)을 넘길 만큼 느리다 | `slowest_stage`의 단계를 줄인다. 생성·검사면 추론 강도와 출력량, 대기면 처리 슬롯, 인증·예약이면 Supabase와 지역 거리다 |
| `capacity` | 예 | 대기 p95 2초 또는 용량 거절 2건 | 동시에 처리할 자리가 모자라다. 10초를 기다렸거나 대기 줄 16자리가 찼으면 503이다 | `admission.rs`의 `MAX_ACTIVE`를 올린다. DB 연결 수도 함께 늘어나므로 DB의 연결 한도를 먼저 확인한다 |
| `slow_auth` | 예 | 인증 p95 2초 또는 인증 장애 2건 | Supabase Auth나 세션 조회가 느리거나 실패한다 | Supabase 상태와 서버·Supabase의 지역 거리를 확인한다 |
| `slow_database` | 예 | 예약 p95 1초 또는 DB 실패 2건 | 예산 예약이나 정산이 느리거나 실패한다 | DB 상태·연결 수·지역 거리를 확인한다 |
| `check_refused` | 아니요 | 검사한 요청의 30% | 검사가 후보를 거부하거나 판정하지 못했다. 두 호출의 비용은 이미 썼다 | 생성 지침을 고친다 |
| `cancelled` | 아니요 | 끝난 요청의 20% | 사용자가 결과를 기다리지 않고 나갔다. 취소한 요청의 예약은 예산에 상한 금액으로 남는다 | `cancelled`의 p50과 실행 중이던 역할을 보고 그 단계를 줄인다 |
| `budget_month`, `budget_day` | 예 | 상한의 80% 또는 예산 거절 2건 | 곧 새 요청이 429로 막힌다 | 요청당 비용과 사용량을 확인한다. 상한은 소유자가 승인한 뒤 올린다 |
| `budget_blocked` | 예 | 차단 상태 또는 차단 거절 2건 | 모델이 다르거나 토큰·비용 상한을 넘어 그 달의 요청을 모두 막았다 | 제공사의 실제 모델과 사용량을 확인한다. 자동으로 풀리지 않는다 |
| `auth_burst` | 예 | 5분에 20건 | 인증 실패가 몰렸다 | `auth_forbidden`이면 허용 UID 목록을, `auth_invalid`면 앱 버전·토큰 갱신과 공격 여부를 본다 |

예산 상한의 80%는 `AI_BUDGET_MICRO_USD`와 `AI_DAILY_BUDGET_MICRO_USD`가 있을 때만 판정한다.
사용자가 적으면 15분 안에 5건이 모이지 않는다. 매일 한 번은 날짜 범위로도 조회한다.

### 15분마다 자동으로 확인한다

`smallnext-ai-health.timer`는 15분마다 `report-ai-metrics --recent 15`를 실행한다.
긴급한 문제를 찾거나(종료 코드 2) 조회에 실패하면 `smallnext-ai-alert.service`를 시작한다.
이 서비스는 같은 조회를 다시 실행하고 `scripts/send_ai_alert.py`로 긴급한 문제의 코드·숫자·기준·할 일을 소유자의 텔레그램으로 보낸다. 조회가 실패하면 점검 자체가 실패했다고 보낸다. 그사이 긴급한 문제가 사라졌으면 보내지 않는다.
메시지에는 집계 숫자와 고정 문구만 들어간다. 목표·답·UID·해시는 들어가지 않는다.
Docker만 멈췄으면 조회 실패로 알린다. 서버 전체가 멈추거나 서버의 인터넷 연결이 끊기면 이 알림도 오지 않는다.
긴급하지 않은 문제는 journal에만 남고 알리지 않는다.
이미 보낸 코드만 있으면 6시간 동안 다시 보내지 않는다. 새 코드가 생기면 바로 보낸다. 보내지 못한 알림은 보낸 것으로 기록하지 않고 1분 뒤 한 번 더 시도한다.

먼저 텔레그램 알림을 준비한다. 토큰은 봇을 조종하는 비밀값이다. 채팅·Issue·셸 명령·브라우저 주소창에 붙이지 않고 아래 편집기에서만 넣는다.

1. 텔레그램에서 `@BotFather`에게 `/newbot`을 보내 봇을 만들고 토큰을 받는다.
2. 만든 봇의 대화를 열고 아무 메시지나 한 번 보낸다. 봇은 먼저 말을 걸 수 없다.
3. 서버에서 설정 파일을 처음 한 번 만들고(다시 만들면 내용이 지워진다) `TELEGRAM_BOT_TOKEN=` 뒤에 토큰을 넣는다. 다음 줄에는 `TELEGRAM_CHAT_ID=`만 적는다. 이 파일에는 두 이름만 쓴다. 예시 파일은 저장소에 두지 않는다.

```sh
sudo mkdir -p /etc/smallnext
sudo install -m 0600 /dev/null /etc/smallnext/alert.env
sudoedit /etc/smallnext/alert.env
```

4. 대화 번호를 확인한다. 출력된 `TELEGRAM_CHAT_ID=숫자`를 같은 파일에 넣는다. 괄호 안의 종류는 넣지 않는다. 메시지를 보낸 지 24시간이 지났으면 다시 보낸다. 번호가 둘 이상이면 다른 사람도 봇에 말을 건 것이다. 5번의 시험 메시지가 내 대화에 오는 번호만 쓴다.

```sh
sudo systemd-run --pipe --wait --quiet -p EnvironmentFile=/etc/smallnext/alert.env \
  /usr/bin/python3 /opt/smallnext/scripts/send_ai_alert.py --chat-id
sudoedit /etc/smallnext/alert.env
```

5. 시험 메시지를 보낸다. 텔레그램에 도착한 것을 확인한 뒤에 timer를 켠다. HTTP 401이면 토큰을, 400이나 403이면 대화 번호와 2번을 확인한다.

```sh
sudo systemd-run --pipe --wait --quiet -p EnvironmentFile=/etc/smallnext/alert.env \
  /usr/bin/python3 /opt/smallnext/scripts/send_ai_alert.py --test
```

6. 서비스와 timer를 설치한다.

```sh
sudo install -m 0644 infra/production/systemd/smallnext-ai-alert.service /etc/systemd/system/
sudo install -m 0644 infra/production/systemd/smallnext-ai-health.service /etc/systemd/system/
sudo install -m 0644 infra/production/systemd/smallnext-ai-health.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl start smallnext-ai-health.service
sudo journalctl -u smallnext-ai-health.service --no-pager -n 20
sudo systemctl enable --now smallnext-ai-health.timer
```

알림이 오지 않으면 `sudo journalctl -u smallnext-ai-alert.service --no-pager -n 20`을 본다. 오류는 고정 문구와 HTTP 상태 코드만 남는다.
토큰이 새어 나갔으면 `@BotFather`의 `/revoke`로 폐기하고 새 토큰을 넣는다.
`sendMessage`(본문 1~4096자)와 `getUpdates`(24시간 보관) 계약은 [Telegram Bot API](https://core.telegram.org/bots/api)에서 2026-12-23에 확인했다.

시험 메시지가 도착하기 전에는 마지막 줄을 실행하지 않는다.
서버 AI가 OFF이거나 이미지에 `--recent`가 없으면 timer를 켜지 않는다. 이전 이미지로 되돌리면 이 확인은 종료 코드 1로 실패하므로 timer를 멈춘다.
이 확인은 AI 요청 기록만 본다. 서버 프로세스가 멈췄는지는 `/health`와 `/ready`로 따로 확인한다.

### 예약 작업의 실패를 알린다

월 삭제와 예산 백업이 실패하면 `smallnext-job-alert@.service`가 위와 같은 텔레그램 설정으로 어느 작업이 실패했는지와 볼 로그를 보낸다. 오류 원문과 값은 보내지 않는다.
실패할 때마다 한 번 보낸다. 보내지 못하면 15분마다 다시 시도하므로, 인터넷이 끊겨서 난 실패도 연결이 돌아온 뒤에 온다. 그동안 같은 작업이 또 실패하면 하나로 합쳐 보낸다. 서버를 다시 켜면 보내지 못한 알림은 사라지므로, 그때는 두 작업의 journal을 직접 확인한다.
위의 1~5번으로 텔레그램 설정을 마친 뒤 설치한다. 서버 AI가 OFF여도 설치할 수 있다. 월 삭제 서비스도 다시 설치해 알림과 이어지게 한다. 마지막 두 줄은 실제로 실패한 것처럼 알림을 하나씩 보내므로, 둘 다 도착하는지 확인한다. 도착하지 않으면 설정을 고치고 같은 줄을 다시 실행한다.

```sh
sudo install -m 0644 infra/production/systemd/smallnext-job-alert@.service /etc/systemd/system/
sudo install -m 0644 infra/production/systemd/smallnext-purge-ai-budget.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl restart smallnext-job-alert@purge.service
sudo systemctl restart smallnext-job-alert@backup.service
```

## 서버 오류를 Sentry로 받는다

`SENTRY_DSN`이 있으면 API가 서버 오류를 Sentry로 보낸다. 없거나 비어 있으면 아무것도 보내지 않는다.
보내는 것은 오류 종류, 코드 위치(파일과 줄), 배포한 source SHA, 환경 이름, 시각이다. SDK가 자기 이름과 버전, 보내지 않고 버린 이벤트 수를 덧붙인다. panic 문구, 로그 문구와 필드, 요청 내용, 계정, IP, 서버 이름, 환경 변수는 보내지 않는다. 문구는 지금처럼 컨테이너 로그에만 남는다. 허용 목록은 `services/api/src/error_reports.rs` 한 곳에 있다. 항목을 늘리는 PR은 되돌리기 어려움이고, 처리방침을 먼저 고친다.

| Sentry의 종류 | 뜻 |
| --- | --- |
| `panic` | 코드가 예상하지 못한 상태로 멈췄다. 그 요청이나 작업만 끝나고 서버는 계속 돈다. 1분마다 도는 유지보수 작업에서 났으면 그 뒤의 삭제가 모두 멈춘다. 위치만으로는 요청과 유지보수를 가리지 못할 수 있으므로, 요청 처리 코드라고 확인하지 못하면 API를 다시 시작한다 |
| `server error` | `tracing::error!`로 남긴 처리 실패다. 만료 기록 삭제, 계정 삭제, 신고 저장, AI 요청의 예약·정산·지표 저장 실패가 여기에 든다. 여러 곳에서 함께 나면 DB부터 본다 |

같은 위치의 오류는 한 시간에 한 번만 보낸다. 서버를 다시 시작하면 다시 센다. 무료 요금제의 월 5,000건을 한 오류가 다 쓰지 않게 하려는 것이다. 따라서 Sentry의 건수는 실제 발생 수가 아니다. 실제 수는 컨테이너 로그에서 센다.
서버가 시작하지 못하거나 통째로 멈춘 것은 Sentry로 오지 않는다. 밖에서 `/ready`를 보는 감시로 확인한다.

처음 켜는 순서다. 1~3은 배포 전에 해도 된다.

1. Sentry의 `minjunkim-labs` 조직(미국 리전, 2026-12-27 확인)에 프로젝트를 만든다. 플랫폼은 Rust, 이름은 `smallnext-api`다. 다른 리전의 조직을 쓰면 처리방침의 저장 국가를 먼저 고친다.
2. 프로젝트의 Security & Privacy에서 `Prevent Storing of IP Addresses`를 켠다. 서버의 IP도 저장하지 않게 한다.
3. Alerts에서 새 이슈와 다시 나타난 이슈를 메일로 받는 알림을 만든다.
4. Sentry가 적힌 처리방침이 `/privacy/`에 공개됐는지, 조직이 체험 기간이 아니라 무료(Developer) 요금제인지 확인한다. 체험 중에 받은 오류는 30일이 아니라 90일 보관된다.
5. Client Keys에서 DSN을 복사해 서버의 `infra/production/.env.production`에 `SENTRY_DSN=`으로 넣는다. DSN은 비밀값은 아니지만 아는 사람은 이벤트를 보낼 수 있으므로 공개하지 않는다. `SENTRY_AUTH_TOKEN`은 쓰지 않는다.
6. 서버의 `/opt/smallnext`에서 시험 오류를 보낸다. Sentry에 `server error: src/main.rs:<줄>`이 source SHA와 함께 보이고 메일이 오면 된다. 설정이 없거나 틀리면 명령이 실패한다. 명령의 성공은 전송을 시도했다는 뜻이고 도착은 Sentry에서 확인한다. 메일이 오지 않아 다시 시험할 때는 먼저 Sentry에서 그 이슈를 Resolve한다. 같은 이슈로 합쳐지면 알림이 오지 않을 수 있다.

```sh
docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml run --rm --no-deps --pull never -T api smallnext-api --test-error-report
```

7. 실행 중인 API에 설정을 넣는다.

```sh
docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml up -d --no-build --pull never api
```

끄려면 `SENTRY_DSN`을 비우고 7번을 다시 실행한다. 이미 보낸 기록은 Sentry에 30일 남는다. 유료 요금제로 바꾸면 보관 기간이 90일이 되므로 처리방침을 먼저 고친다.
보관 기간은 [Sentry 문서](https://docs.sentry.io/security-legal-pii/security/data-retention-periods/)에서 2026-12-27에 확인했다.

## 제안 신고를 읽는다

보관 중인 신고를 최근 것부터 JSON 배열로 출력한다. 각 항목은 신고한 UTC 날짜·제안 종류·이유·제안 글이다.

```sh
docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml run --rm --no-deps --pull never -T reports
```

`reports` 서비스는 컨테이너 로그를 남기지 않는다. 신고 글이 로그 파일에 들어가므로 `api` 서비스로 실행하지 않는다.

제안 글에는 사용자의 목표 표현이 들어 있을 수 있다. 출력을 Issue·로그·저장소에 붙이지 않는다. 신고는 90일 뒤 자동으로 지워진다.
고쳐야 할 문제는 신고 글 대신 유형만 Issue에 적는다.

## 6. 확인 결과와 미확인 범위를 기록한다

#164에 확인 UTC 시각·배포 이미지 태그 또는 ID·source SHA·200/200/404 결과·timer 실행 결과만 기록한다.
실제 도메인의 공인 TLS 인증서 유효성도 확인한다. 로컬 HTTP smoke로 공인 TLS를 확인했다고 보고하지 않는다.

iOS 설정과 빌드 명령은 [iOS 연결](SERVER_AI.md#ios-연결)과 [개발 환경](DEVELOPMENT.md#ios)을 따른다.
#164의 Release 익명 로그인은 아래 인증 전용 테스트를 사용한다. [확정 범위](https://github.com/minjunkim-labs/smallnext/issues/164#issuecomment-6286553318)와 [준비 티켓 #191](https://github.com/minjunkim-labs/smallnext/issues/191)을 따른다. 그 범위의 플래그 OFF 조건은 iOS 플래그를 켠 1.0.0부터 적용하지 않는다.
유료 API·사람 검토·실기기·공개 승인은 각각 별도 확인 범위다.

### Release 인증 전용 검증

이 절차는 실제 실행 승인을 받은 뒤 사람이 수행한다. 준비 구현·기본 skip은 실제 인증 성공의 근거가 아니다.
테스트는 제품의 기능 플래그와 관계없이 돈다. 화면을 누르지 않으므로 제품의 AI 요청은 일어나지 않는다. 테스트가 여는 앱이 Crashlytics를 시작하지 않도록 아래 명령은 `SMALLNEXT_FIREBASE_*` 값을 비운다.
기존 `SupabaseAnonymousIdentity`를 직접 사용한다. 제품의 Keychain session과 분리한 고유 service·key를 만들고 자기 key만 제거한다.
검증 transport는 Release 번들의 프로젝트로 보내는 `POST /auth/v1/signup` 한 번만 허용한다. redirect·재시도·AI 요청을 거부한다.
CAPTCHA 설정이 있으면 기존 앱 sheet에서 사람이 완료한다. 부분 설정은 실패한다. CAPTCHA를 임의로 끄지 않는다.
실제 CAPTCHA 검증에는 [#193](https://github.com/minjunkim-labs/smallnext/issues/193)의 callback 서명 수정과 selector 회귀가 포함된 빌드를 사용한다.
이 회귀는 navigation callback 등록만 확인한다. 실제 CAPTCHA 성공은 위 절차에서 따로 확인한다.

1. Release 공개 client 설정·대상 Supabase 프로젝트·익명 인증 허용 상태를 확인한다. [iOS 연결](SERVER_AI.md#ios-연결)의 설정을 사용한다. 토큰·UID·key·설정 원문을 결과에 복사하지 않는다.
2. 기존 검사와 충돌하지 않는 본인 소유 simulator를 선택한다. 아래 `SIMULATOR_UDID`를 해당 UUID로 바꾼다. 저장소 기준 Xcode를 선택한다.
3. 아래 명령을 실행한다. 익명 계정이 서버에 한 개 생길 수 있다. Keychain 정리는 서버의 익명 계정을 삭제하지 않는다. 실패했을 때 자동 재실행하지 말고 프로젝트 상태를 먼저 확인한다.

```sh
TEST_RUNNER_SMALLNEXT_LIVE_AUTH_CHECK=1 \
python3 ~/.agents/tools/agent_workflow.py check -- \
xcodebuild -project apps/ios/Smallnext.xcodeproj -scheme Smallnext \
  -configuration Release ENABLE_TESTABILITY=YES \
  SMALLNEXT_FIREBASE_APP_ID= SMALLNEXT_FIREBASE_SENDER_ID= \
  SMALLNEXT_FIREBASE_PROJECT_ID= SMALLNEXT_FIREBASE_API_KEY= \
  -destination 'platform=iOS Simulator,id=SIMULATOR_UDID' \
  -onlyUsePackageVersionsFromResolvedFile -skipPackageUpdates \
  -only-testing:SmallnextTests/ReleaseAuthValidationTests/testOptInReleaseAnonymousAuthentication \
  -test-timeouts-enabled YES -maximum-test-execution-time-allowance 180 \
  CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY=- CODE_SIGNING_REQUIRED=NO test
```

[`TEST_RUNNER_`](https://developer.apple.com/documentation/xcode/environment-variable-reference)는 Xcode가 접두사를 제거한 뒤 테스트 프로세스로 전달한다.
[`ENABLE_TESTABILITY=YES`](https://developer.apple.com/documentation/xcode/build-settings-reference)는 Release의 `@testable import`를 허용하는 해당 명령의 설정이다.
명시적 opt-in이 없으면 신원·Keychain·네트워크 생성 전에 skip한다. Debug에서 opt-in하면 실패한다.
일반 로컬 검사·CI에는 opt-in을 설정하지 않는다. 이 경로는 앱 사용자에게 로그인 버튼을 추가하지 않는다.
테스트에는 실제 토큰·UID·key·HTTP 본문·공급자 오류 원문을 출력하는 진단 코드를 추가하지 않는다.

4. 성공하면 #164에 source SHA·Xcode 버전·Release·익명 인증 성공·Auth 요청 1회·로컬 session 정리 결과만 기록한다. 테스트 로그·xcresult 원문을 공개 첨부하지 않는다.
5. 실패·취소·timeout이면 성공으로 표시하지 않는다. 자기 session 정리 실패가 있으면 테스트가 기록한 고정 오류를 남긴다. 프로세스가 강제 종료되면 정리를 보장할 수 없으므로 해당 simulator를 본인 검증 절차로 정리한다.

이 검증은 Supabase 인증만 확인한다. 실제 서버 배포·TLS·200/200/404·timer·AI 호출·실기기 완료는 각각 별도 근거가 필요하다.

## 예산 백업과 복원 검사

개발은 로컬 PostgreSQL과 인증 fixture를 사용한다. 기존 Supabase 프로젝트는 운영 준비용이다.
개발·CI의 `TEST_DATABASE_URL`에 운영 연결을 지정하지 않는다.
백업은 운영 DB와 분리한 Git 밖 `0700` 폴더에 보관한다. 생성 파일과 설정은 `0600`으로 제한한다.
`age` 공개 recipient만 백업 호스트에 배치한다. 복호화 identity는 별도 경로의 복구 기기에 둔다.
identity의 별도 안전한 복사본 보관은 사람이 완료한다.

```sh
python3 scripts/backup_ai_budget.py snapshot \
  --directory /PRIVATE/BACKUP_DIRECTORY --recipients-file /PRIVATE/RECIPIENTS_FILE
python3 scripts/backup_ai_budget.py check-restore /PRIVATE/BACKUP_DIRECTORY/SNAPSHOT.age \
  --identity-file /SEPARATE/IDENTITY_FILE
python3 scripts/backup_ai_budget.py expire --directory /PRIVATE/BACKUP_DIRECTORY
```

`snapshot`은 읽기 전용 `BACKUP_DATABASE_URL` 환경변수를 사용한다.
공식 CA 파일의 호스트 경로는 `BACKUP_SSL_ROOT_CERT_FILE`로 지정한다. 컨테이너에 읽기 전용으로 연결한다.
셸의 입력 기록에 비밀 값을 넣지 않는다. 보호한 파일에서 환경변수로 읽는다.
예시는 [백업 설정](../infra/production/.env.backup.example)을 따른다.
`check-restore`는 명시한 로컬 `TEST_DATABASE_URL`의 새 격리 schema만 사용한다.
운영 복원 명령은 제공하지 않는다. 복구 시 현재 UTC 월을 항상 차단하고 기존 비용을 낮추지 않는다.
복원 검사 성공은 AI 재개 승인이나 최신 실제 비용 확인을 대신하지 않는다.
파일명과 암호문 내부의 최초 생성 시각을 검증한다. 복사나 mtime 변경으로 7일 기한을 연장하지 않는다.

timer 정의는 00:00/12:00 UTC에 백업한다. `age`·Docker·보호한 설정·[실패 알림](#예약-작업의-실패를-알린다)이 필요하다.
실제 서버의 `/etc/smallnext/backup.env`와 외부 백업 경로를 준비한다.
`smallnext-job-alert@backup.service`의 메시지가 도착하기 전에는 timer를 활성화하지 않는다.
실제 timer 설치·자동 만료·실패 알림·정기 복원·RPO/RTO 달성 검증은 #164에서 수행한다.

## CAPTCHA와 접근 제한의 배포 전 조건

Caddy는 `/auth/captcha/`에서 정적 Turnstile 페이지를 제공한다.
iOS와 Android에는 HTTPS 원점인 `SMALLNEXT_AUTH_CAPTCHA_URL`과 공개 `SMALLNEXT_TURNSTILE_SITE_KEY`를 함께 지정한다.
페이지는 iOS `webkit.messageHandlers.turnstile`과 Android `smallnextTurnstile`(문자열 JSON) 다리를 지원한다. Android 다리를 더한 `bridge.js`를 배포한 뒤 Android 값을 켠다.
앱은 정확한 원점·main frame·nonce를 검증하고 신규 익명 가입에만 CAPTCHA 토큰을 전달한다.
기존 세션 갱신은 CAPTCHA를 요구하지 않는다. 토큰·페이지 query·UID를 로그에 남기지 않는다.
Turnstile widget은 도메인을 정한 뒤 [베타 계정 준비 wizard](#베타-계정을-준비한다)의 안내에 따라 사람이 만든다. Supabase CAPTCHA 활성화는 보류한다.
도메인 준비 후 실제 iOS·Android 가입·취소·실패를 검증하고 활성화한다.
운영 서버의 고정 egress IP와 승인한 관리 접속 경로가 정해지면 #164 전에 DB IP 제한을 적용한다.
익명 가입 제한은 IP당 시간당 30회다. 부하 근거 없이 연결 수와 제한 값을 조정하지 않는다.
관리자 MFA는 앱 사용자의 MFA와 별도다. 관리자 인증 앱을 등록하고 접근 수단을 안전하게 보관한다.

## 개인정보 처리방침·지원·계정 삭제 요청 페이지

Caddy는 `/privacy/`, `/support/`, `/delete-account/`에서 정적 페이지를 제공한다. 원본은 `infra/production/site/`다.
문안은 [#240](https://github.com/minjunkim-labs/smallnext/issues/240)의 초안이다. #238·#239가 반영된 뒤 사람이 `[확정 필요]` 항목을 채워 확정한다.

`/delete-account/`는 Google Play의 [계정 삭제 요구사항](https://support.google.com/googleplay/android-developer/answer/13327111?hl=en)(2026-12-24 확인)에 맞춘 페이지다. Play Console 데이터 보안 양식의 계정 삭제 URL에 이 주소를 넣는다.
배포 전에 요청받을 이메일 주소를 두 곳에 넣는다: 버튼의 `mailto:` 바로 뒤, `받는 주소`의 `[확정 필요]`. 주소가 없으면 버튼이 받는 사람 없는 메일을 연다.
이미 실행 중인 Caddy는 바뀐 `Caddyfile`을 스스로 다시 읽지 않는다. 배포 스크립트도 Caddy를 다시 시작하지 않는다. `Caddyfile`을 바꾼 배포 뒤에는 서버의 `/opt/smallnext`에서 다시 시작하고, 브라우저로 `/delete-account/`가 열리는지 확인한다.

```sh
docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml restart caddy
```

### 이메일로 받은 삭제 요청을 처리한다

받은 날부터 10일 안에 결과를 답장한다. 익명 계정에는 이름과 이메일이 없으므로 요청에 적힌 날짜와 휴대폰 종류로 찾는다.

1. Supabase SQL Editor에서 날짜 범위를 바꿔 후보를 찾는다. 시각은 UTC다. `user_agent`는 휴대폰 종류를 가늠하는 참고값이다.

   ```sql
   SELECT u.id, u.created_at,
     greatest(u.created_at, u.last_sign_in_at, max(s.created_at), max(s.updated_at), max(s.refreshed_at) AT TIME ZONE 'UTC') AS last_used,
     array_agg(DISTINCT s.user_agent) AS agents
   FROM auth.users u LEFT JOIN auth.sessions s ON s.user_id = u.id
   WHERE u.is_anonymous IS TRUE
     AND u.created_at >= '2026-01-01' AND u.created_at < '2026-01-08'
   GROUP BY u.id, u.created_at, u.last_sign_in_at ORDER BY u.created_at;
   ```

2. 처음 쓴 날(`created_at`), 마지막으로 쓴 날(`last_used`), 휴대폰 종류(`agents`)가 모두 요청과 맞는 계정만 후보로 남긴다. 후보가 정확히 하나일 때만 `SELECT smallnext_delete_anonymous_user('<id>');`를 실행하고 `true`를 확인한다. 세션도 함께 지워진다. 그 계정의 일일 사용 횟수는 보통 31일 안에 자동으로 지워진다.
3. 후보가 없거나 둘 이상이면 지우지 않는다. 날짜를 한 번 더 묻고, 그래도 좁혀지지 않으면 찾지 못했다고 답장한다. 찾지 못한 계정도 마지막 사용 뒤 180일이 지나면 자동으로 지워진다고 함께 알린다.

## 서버 AI를 켠다

[#242](https://github.com/minjunkim-labs/smallnext/issues/242)의 유료 실행을 승인한 뒤에 따른다. 1~6단계를 마친 서버에서 두 번에 나누어 켠다.
환경 파일과 배포 명령의 `--server-ai`가 같은 상태를 가리켜야 한다. 다르면 스크립트는 실행 중인 API를 건드리지 않고 멈춘다. Compose는 환경 파일보다 셸 변수를 먼저 쓰므로, 스크립트는 `PATH`·`HOME`과 Docker 연결 변수 말고는 서버의 셸 변수를 Compose에 넘기지 않는다.

| `--server-ai` | 환경 파일 | 쓸 수 있는 사람 |
| --- | --- | --- |
| `off`(기본값) | `USER_SERVER_AI=0`이거나 줄이 없음 | 없음 |
| `allowlist` | `USER_SERVER_AI=1` | `AI_ALLOWED_SUPABASE_UIDS`에 적은 익명 계정 |
| `public` | `USER_SERVER_AI=1`, `AI_PUBLIC_ACCESS=1` | 모든 익명 계정 |

API는 `USER_SERVER_AI=1`이 있을 때만 켜진다. 줄이 없거나 다른 값이면 꺼져 있고, 앱의 피처 플래그 `user_server_ai`는 서버에 영향을 주지 않는다. 배포 스크립트는 `off`일 때 `0`을 직접 넘긴다.

켜려면 [서버 환경 파일 예시](../infra/production/.env.production.example)에서 AI ON에 필요하다고 적은 값이 모두 맞아야 한다. 스크립트는 새 이미지의 API에 설정을 먼저 읽혀 본다. API가 거부하면 거부한 까닭과 빈 설정의 이름만 출력하고, 실행 중인 API를 그대로 둔 채 멈춘다.
SSH로 배포하면 이 출력이 보이지 않는다. 까닭을 보려면 서버에서 `python3 /opt/smallnext/scripts/deploy_production.py`를 같은 인자로 실행하되 `--target local --bundle /opt/smallnext/bundle`로 바꾸고 `--ssh-host`를 뺀다. 설정이 맞으면 이 명령도 실제로 배포한다.

1. 서버의 `.env.production`에 [실제 연결 전에 설정할 값](SERVER_AI.md#실제-연결-전에-설정할-값)을 넣는다. 그 목록의 6번에 있는 유료 시험은 아래 3단계에서 하고, 끝날 때까지 월·하루 예산을 시험 한도(`3000000`)로 둔다.
2. 4단계의 명령에 `--server-ai allowlist`를 더해 배포한다. 기동 뒤 AI 경로 세 개가 로그인 없는 요청에 401을 답하는지 스크립트가 확인한다. 제공사는 호출하지 않는다.
3. 허용한 계정으로 [유료 시험과 계정 삭제 확인](SERVER_AI.md#실제-연결-전에-설정할-값)(6번)을 끝낸다.
4. 모두에게 열기 전에 [CAPTCHA와 접근 제한](#captcha와-접근-제한의-배포-전-조건)을 켠다. 이 상태는 스크립트가 확인하지 못한다.
5. `AI_PUBLIC_ACCESS=1`과 [공개 예산](SERVER_AI.md#비용과-보관)을 넣고 `--server-ai public`으로 배포한다. 처리방침·지원·계정 삭제 요청 페이지에 `[확정 필요]`나 받는 사람 없는 `mailto:`가 남아 있으면 멈춘다.
6. [15분 확인 timer](#15분마다-자동으로-확인한다)를 켠다.

새 API를 시작한 뒤에 배포가 실패하면 AI를 켠 API가 남을 수 있다. 스크립트가 `The new API may be running with server AI ON`을 출력하면 원인을 찾기 전에 먼저 끈다. AI를 켜는 배포에서 `Deployment failed`만 나오면 새 API를 시작하기 전에 멈춘 것이라, 이 배포 때문에 켜진 것은 없다.
AI를 끄려던 `off` 배포가 실패하면 전에 켠 API가 그대로 남았을 수 있다. 이때도 아래 명령으로 끈다.
스크립트를 직접 중단했거나 SSH 배포가 실패했으면 어느 단계였는지 알 수 없다. 서버에서 배포 스크립트가 아직 돌고 있지 않은지 먼저 보고, `docker ps`로 API 컨테이너를 언제 만들었는지 확인해 정한다.

끄려면 환경 파일에 `USER_SERVER_AI=0`을 적고 서버의 `/opt/smallnext`에서 API만 다시 만든다. `env -i`는 셸에 남은 값이 환경 파일을 바꾸지 못하게 한다. 셸의 `DOCKER_HOST`로 Docker에 연결하는 서버면 `HOME` 뒤에 `DOCKER_HOST="$DOCKER_HOST"`를 더한다.

```sh
env -i PATH="$PATH" HOME="$HOME" USER_SERVER_AI=0 docker compose --env-file infra/production/.env.production --env-file infra/production/.env.image \
  -f infra/production/compose.yaml up -d --no-build --pull never api
```

## 7. 직전 이미지로 되돌린다

배포 전에 직전 검증 이미지의 세 asset, 버전과 source SHA를 별도 경로에 보존한다.
같은 배포 명령에 직전 묶음의 `--bundle`, `--version`, `--source-sha`를 넣어 다시 실행한다.
새 이미지로 다시 빌드하지 않는다. 서버 AI가 켜져 있으면 같은 `--server-ai`를 함께 넣는다. 마이그레이션 0009를 포함하지 않은 이미지에는 제안 신고 경로가 없어 켠 상태의 확인에 실패하므로, 먼저 서버 AI를 끄고 되돌린다. 되돌린 뒤 스크립트의 상태 확인 결과와 `.env.image`의 이미지 ID를 다시 확인한다.
월 삭제 timer도 되돌린 이미지에서 `purge-ai-budget`을 실행할 수 있어야 한다.

이미지 롤백은 DB 마이그레이션을 되돌리지 않는다. 이전 이미지와 현재 DB의 호환성을 먼저 확인한다.
되돌릴 이미지도 migrate를 먼저 실행한다. 이미지가 모르는 새 마이그레이션이 DB에 있을 때의 동작은 이미지에 따라 다르다.

| 되돌릴 이미지 | 동작 |
| --- | --- |
| 마이그레이션 0008을 포함한 이미지부터 | 모르는 마이그레이션을 건너뛰고 배포를 이어 간다. 아는 마이그레이션의 내용이 다르거나 적용이 중간에 끊겼으면 실패한다 |
| 그 이전 이미지 | DB에 0008 이상이 적용됐으면 migrate가 실패한다. 배포 스크립트는 컨테이너를 바꾸기 전에 멈추고 실행 중인 이미지를 유지한다. 이 스크립트로는 되돌릴 수 없으므로 고친 새 이미지를 배포한다 |

0009를 포함하지 않은 이미지는 제안 신고를 지우거나 출력하지 못한다. 0010을 포함하지 않은 이미지는 오래 쓰지 않은 익명 계정을 지우지 못한다. 이런 이미지로 되돌린 동안에는 매월 한 번 0010을 포함한 이미지로 지운다.
0010을 포함한 이미지는 시작하기 전에 0010을 적용해야 한다. 배포 스크립트는 migrate를 먼저 실행한다. 적용하지 않으면 API는 시작하지만 익명 계정을 지우지 못하고 1시간마다 오류 로그를 남긴다. `purge-ai-budget`은 다른 기록을 지운 뒤 실패로 끝난다.
0010을 적용하고 새 이미지를 시작하면 이미 180일이 지난 익명 계정을 바로 지운다. 이미지를 되돌려도 지운 계정은 돌아오지 않는다.

```sh
SMALLNEXT_API_IMAGE=smallnext-api:release-NEWER_DIGEST \
  docker compose --env-file infra/production/.env.production \
  -f infra/production/compose.yaml run --rm --no-deps --pull never -T api purge-ai-budget
```

호환성이 확인되지 않으면 배포를 보류한다. 운영 DB를 삭제하거나 과거 백업으로 자동 복원하지 않는다.

## 로컬 검증 범위

```sh
make api-image-build
make api-image-check
```

검사는 고정 테스트 PostgreSQL과 운영 Caddy→API를 로컬에서 실행한다.
월 삭제는 테스트용 격리 schema를 사용한다. 배포 검사는 로컬에서 만든 합성 Draft 형식 묶음을 사용한다.
실제 배포 스크립트로 묶음 복사·적재·Compose 기동·상태 확인을 실행한다.
합성 묶음의 성공은 GitHub CI 원본의 provenance나 실제 서버의 SSH·TLS를 증명하지 않는다.
