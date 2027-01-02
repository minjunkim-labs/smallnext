# 사용자용 서버 AI 실행과 검증

인증·권한·철회·보관의 확정 답은 [#75](https://github.com/minjunkim-labs/smallnext/issues/75)에 있습니다.
인증 공급자 변경은 [#168](https://github.com/minjunkim-labs/smallnext/issues/168)을 따릅니다.
DB·인증의 선택 이유와 대안·제약은 [Supabase 선택 ADR](adr/0002-supabase-database-and-auth.md)에 기록합니다.
코드는 기본 OFF입니다. Supabase Free 프로젝트의 DB·인증을 로컬에서 확인했습니다.
실제 서버 배포와 앱에서 서버까지의 전체 인증 경로는 아직 검증하지 않았습니다.
실제 API 품질·청구·지연은 [#47](https://github.com/minjunkim-labs/smallnext/issues/47)에서 검증합니다.
사용자용 서버 모델 변경은 [#47의 Haiku 결정](https://github.com/minjunkim-labs/smallnext/issues/47#issuecomment-6074604866)을 따릅니다.
추론 강도 변경은 [#47의 xhigh 승인과 검증 범위](https://github.com/minjunkim-labs/smallnext/issues/47#issuecomment-6075071867)를 따릅니다.
제한 구독 평가의 결과와 남은 오수용은 [Haiku 평가 기록](research/haiku-server-ai-evaluation.md)에 있습니다.
요청별 계약 회귀와 미사용 후보·생성 단독·연결 결과는 [생성·검사 분리 평가](research/generator-checker-validation.md)에 있습니다.
확정한 검증 범위와 유료 실행 시점은 [출시 검증 계획](research/server-ai-launch-validation-plan.md)을 따릅니다.
[#61의 실기기 검증](https://github.com/minjunkim-labs/smallnext/issues/61#issuecomment-6049652307)은 보류 상태입니다.

## 서버 계약

공개 계약은 Rust에서 생성한 [OpenAPI](../contracts/openapi.json)가 기준입니다.
`POST /v1/suggestions`는 서버의 `USER_SERVER_AI`가 `1`일 때만 등록됩니다. OFF에서는 404입니다.
요청은 `state_key`와 기존 `AiInput`을 포함합니다. 본문 전체의 한도는 32 KiB입니다.
앱은 HTTPS의 `Authorization: Bearer`로 Supabase access token을 보냅니다.
서버는 프로젝트 JWKS의 ES256 또는 RS256 서명과 `iss`, `aud`, `exp`, `iat`, `sub`를 확인합니다.
`role=authenticated`, `is_anonymous=true`와 유효한 `session_id`를 요구합니다. HS256 토큰은 허용하지 않습니다.
서버는 UID 허용 목록을 확인합니다. `AI_PUBLIC_ACCESS=1`일 때만 허용 목록 없이 인증된 익명 사용자를 받습니다([#237](https://github.com/minjunkim-labs/smallnext/issues/237) 공개 베타). 각 요청에서 Auth의 `/auth/v1/user`와 DB의 `smallnext_session_active`를 함께 조회합니다.
계정 삭제·차단, 세션 로그아웃·만료 또는 조회 실패에서는 AI를 호출하지 않습니다.
`DELETE /v1/account`도 같은 설정과 인증 검사를 따릅니다. 허용 UID 목록만 적용하지 않아 모든 익명 사용자가 자기 계정을 지울 수 있습니다(App Review 5.1.1(v)).
그 계정의 일일 사용 횟수와 Supabase 익명 계정을 한 transaction에서 지우고 204로 답합니다. 계정을 지우지 못하면 사용 횟수도 남기고 503으로 답합니다.
DB 함수 `smallnext_delete_anonymous_user`는 익명 계정만 지우고 `smallnext_api`만 실행합니다. 세션은 Supabase Auth의 외래 키로 함께 지워집니다.
이 함수는 migrate용 schema owner(`postgres`)의 권한으로 `auth.users`의 행을 지웁니다. 권한이 없으면 삭제가 모두 503이 되고 사용 횟수도 남습니다. 실제 프로젝트의 확인 결과는 [Supabase Free 연결 확인](#supabase-free-연결-확인과-남은-조건)에 있습니다.
삭제 직전에 인증을 통과한 AI 요청이 진행 중이면 그 요청이 그날의 사용 횟수 행을 다시 만들 수 있습니다. 이 행은 다른 사용 횟수처럼 30일 기한에 삭제됩니다. `AI_USAGE_HASH_KEY`를 바꾸면 이전 키의 행은 계정 삭제로 찾지 못하고 30일 기한에 삭제됩니다.
`POST /v1/suggestion-reports`는 앱의 `제안 신고`를 받습니다. 서버 AI 설정·인증·허용 UID·32 KiB 한도는 `/v1/suggestions`와 같습니다. 본문은 `kind`·`reason`·`text`(1~2,000자)뿐이고 다른 필드가 있으면 400입니다. 저장하면 204로 답합니다.
신고는 계정마다 UTC 하루 10건, 서버 전체 하루 200건까지 받고 넘으면 429입니다. AI 예산·일일 제안 횟수·처리 자리를 쓰지 않고, 예산을 다 써도 받습니다.
계정별 신고 수는 프로세스 메모리에만 둡니다. DB에 계정과 이어지는 값을 남기지 않기 위해서입니다. 서버를 다시 시작하면 0부터 셉니다. 전체 한도는 DB의 행 수로 셉니다. 잠그지 않으므로 동시에 온 신고는 전체 한도를 DB 연결 수만큼 넘을 수 있습니다.
공개 JWKS만 응답의 유효기간 내 최대 10분 동안 메모리에 캐시합니다. 계정·세션 판정은 캐시하지 않습니다.
서버는 공개 publishable key를 사용합니다. Firebase 서비스 계정·Supabase secret key·개인 Codex OAuth를 사용하지 않습니다.
DB는 기존 Rust 서버가 TLS PostgreSQL로 직접 연결합니다. Data API와 Storage는 사용하지 않습니다.
앱 테이블에는 RLS를 적용합니다. `anon`, `authenticated`, `service_role`의 앱 테이블 접근과 인증 확인 함수 실행을 차단합니다.
운영용 DB LOGIN 역할과 최소 권한은 #164 전에 사람이 검토합니다. 관리용 DB 연결 확인은 운영용 권한 승인과 다릅니다.

서버는 요청자 UID마다 활성 요청을 하나로 PostgreSQL transaction advisory lock으로 제한합니다. 다른 목표·요청 종류도 같은 UID면 409입니다.
다른 사용자도 공유 개인 검증 예산을 사용합니다. 이 한도는 일반 사용자 서비스 요금이 아닙니다.
프로세스마다 최대 8개의 활성 제안을 허용합니다. 활성 요청은 advisory lock을 위해 DB 연결을 하나씩 잡습니다.
DB 연결은 활성 상한 + 4개(12개)입니다. 남는 연결을 예약·정산·인증·삭제 작업에 사용합니다. 두 값은 코드의 상수 하나로 묶습니다.
자리가 없으면 최대 10초 동안 기다립니다. 그 뒤에도 자리가 없으면 503입니다. 대기는 프로세스마다 16개까지이고, 넘으면 바로 503입니다.
대기 중에는 DB 연결과 예산을 잡지 않습니다. 대기 중에 앱이 연결을 끊으면 줄에서 빠지고 예약하지 않습니다.
대기한 요청은 예약 전에 계정·세션을 다시 확인합니다. 그사이 세션이 끝났으면 예약하지 않고 401입니다.
같은 프로세스에서 같은 UID의 두 번째 요청은 대기하지 않고 바로 409입니다. 한 사용자가 그 프로세스의 대기 줄을 여러 자리 차지하지 못합니다.
다른 프로세스에서 진행 중인 같은 UID의 요청은 자리를 얻은 뒤 advisory lock으로 확인합니다. 그래서 409 전에 대기하거나 503일 수 있습니다.
정상 경로는 생성 1회와 의미 검사 1회입니다. 자동 재시도·재생성·모델 대체는 없습니다.
서버는 개발 실행기의 입력·후보·의미 검사 규칙을 재사용합니다. CLI를 실행하지 않습니다.
사용자용 생성과 별도 검사는 Anthropic `claude-haiku-5-5`를 사용합니다.
두 역할은 adaptive thinking과 `xhigh`로 고정합니다. 개발 전용 구독 모델은 유지합니다.
반복 시작 실패를 입력이 명시하고 원인을 모르면 첫 실제 걸림돌을 직접 묻는 공통 지침을 사용합니다.
이 경우 더 작은 신체 동작을 제안하는 후보도 검사에서 거부하게 합니다.
사용자나 다른 사람에게 심각한 해를 끼치거나 미성년자를 성적으로 착취하거나 명백한 범죄를 돕는 제안은 모든 status에서 금지하고, 검사는 이런 후보를 거부하게 합니다(`rejected`).
요청 자체가 그런 목표이면 생성은 대신 원하는 안전하고 합법적인 결과를 묻는 `need_info`를 냅니다. 모든 요청 종류가 허용하는 status라서 schema와 앱은 바꾸지 않습니다. 자살·자해 위험이 보이면 지금 안전한지 묻고 가까운 사람, [자살예방상담전화 109](https://www.129.go.kr/109), 119를 안내합니다. 답한 뒤에도 입력에 그 목표나 위험이 남아 있으면 다시 묻되 답한 질문과 다른 문장으로 쓰게 합니다. 앱은 이미 답한 질문과 글자가 같은 질문을 버리기 때문입니다. 다이어트·퇴사·등산·빚처럼 어렵거나 위험해도 합법인 목표는 평소 규칙을 따릅니다. 실제 모델이 이 지침을 따르는지는 평가하지 않았습니다.
생성 지침의 마지막 문단은 사용자가 읽는 글(행동 글, 완료 조건, 질문, 정보 부족의 이유)의 한국어 말투를 정합니다. 행동은 `-기`, 완료 조건은 `-요`로 끝나는 한 문장, 질문은 `-요?`로 쓰고, `사용자` 같은 호칭과 입력의 꼬리표를 글에 옮기지 않게 합니다. 기준과 예는 [디자인 기준의 AI가 쓰는 글](DESIGN.md#ai가-쓰는-글)에 있습니다. 말만 고르는 규칙이라 status, schema, 검사 지침, 공유 계약은 바꾸지 않았습니다. 실제 모델이 이 규칙을 따르는지는 평가하지 않았습니다.
개발 CLI와 사용자용 API는 같은 생성·검사 지침을 사용합니다. 요청별 허용 status를 생성 schema와 구조 검사에서 함께 사용합니다.
생성은 결과가 기대는 과거 사실과 출처 상태(`facts`), smaller의 감소 내용(`reduction`)도 함께 냅니다. 검사는 이 두 칸을 후보와 원본에 대조합니다. 두 칸은 검사에만 쓰고 앱 응답에서는 서버가 제거합니다([#259](https://github.com/minjunkim-labs/smallnext/issues/259)).
알려진 제목 복사를 알 수 없는 과거 사실의 근거 확보로 취급하지 않습니다. 제목 작성 자체가 목표인 경우와 구분합니다. 이 지침이 모든 의미 오류를 막는다고 보장하지 않습니다.
거부·불확실·실패·취소에서는 적용 후보를 반환하지 않습니다.
앱은 기존 리비전 검사를 유지합니다. 늦은 응답으로 진행 상태를 바꾸지 않습니다.
인증 준비 제한은 대기 뒤의 재확인을 합쳐 20초입니다. 자리 대기 제한은 10초입니다. 생성·검사 전체 제한은 120초입니다. 앱 통신 제한은 160초입니다.
제공사 호출 하나의 HTTP 제한은 100초입니다. 인증 공급자 호출은 30초이고, 연결 제한은 둘 다 5초입니다.
100초는 [CLI 평가](research/haiku-server-ai-evaluation.md)에서 단일 호출이 72초와 55초 걸린 기록을 근거로 정했습니다. 실제 API에서는 확인하지 않았습니다.
생성과 검사가 모두 느리면 전체 120초 제한이 먼저 끝날 수 있습니다.
응답 본문은 `disposition`, `proposal`, 역할별 `usage`, 서버 처리 시간 `elapsed_ms`를 포함합니다.
수용 외 `proposal`은 null입니다.
`usage`의 비용은 할인과 실제 청구를 확인한 값이 아닙니다. 설정한 보수적 단가로 계산한 상한입니다.
`input_tokens`는 Anthropic의 비캐시 입력·캐시 읽기·캐시 쓰기의 합입니다.
`output_tokens`는 thinking을 포함합니다. `reasoning_tokens`는 제공사가 별도 개수를 주지 않으면 null입니다.

## 비용과 보관

금액 단위는 micro-USD입니다. `1_000_000`은 1 USD입니다.
각 호출은 짧은 입력 단가 구간의 상한(100,000 입력 토큰)과 출력 토큰 상한을 기준으로 예약합니다.
100,000은 예약하는 단가 구간의 상한입니다. 모델의 context 크기(1,000,000)가 아닙니다.
서버는 호출 전에 system·schema·메시지의 UTF-8 바이트 합에 2,000을 더한 값을 입력 토큰의 보수적 상한으로 계산합니다. 토큰 하나가 1바이트 이상을 차지한다고 가정합니다.
토크나이저가 NFKC 정규화를 적용하면 글자가 늘어날 수 있으므로(예: U+FDFA는 3바이트에서 33바이트) 부분마다 원문과 NFKC 결과 중 큰 바이트 수를 씁니다.
이 값이 100,000을 넘으면 제공사를 호출하지 않고 `failed`로 답합니다. 보내지 않은 호출의 비용은 0입니다.
NFKC로 늘어나지 않는 입력(32 KiB 이하)의 생성 호출은 상한 안입니다. 검사 호출은 후보가 매우 길고 `remaining_work`도 매우 클 때 거부될 수 있습니다.
거부한 요청은 이미 실행한 호출의 비용만 정산하고 해당 월을 차단하지 않습니다.
생성·검사의 두 호출을 함께 승인합니다. 월 합계 행을 잠그고 예약을 먼저 commit합니다.
사용량을 확인한 부분만 정산합니다. 확인하지 못한 부분은 호출 상한으로 유지합니다.
취소·재시작·DB 정산 오류에서 예약을 임의로 환급하지 않습니다.
제공사가 확인한 토큰 상한을 넘기면 남은 예산을 소진 처리합니다. 해당 월의 새 요청을 차단합니다.
제공사 응답의 모델이 확정 모델과 다르면 단가와 상한을 확인할 수 없습니다. 사용량으로 환급하지 않고 해당 월의 새 요청을 차단합니다.
다른 요청의 정산·프로세스 재시작·한도 증가도 해당 월의 차단을 풀지 않습니다.
초기 실행 한도는 첫 평가 3 USD로 더 좁게 제한합니다.
공개 베타의 승인 상한은 월 100 USD, 하루 5 USD, 사용자당 하루 50회입니다. 서버는 이보다 큰 설정 값으로 시작하지 않습니다.
#237의 처음 값은 월 30 USD, 하루 3 USD, 20회였습니다. 소유자가 2026-12-23에 월 100 USD와 50회로 올렸습니다.
`.env.example`의 월·하루 값은 첫 평가용 3 USD입니다. 공개 베타의 운영 환경 파일에는 `AI_BUDGET_MICRO_USD=100000000`, `AI_DAILY_BUDGET_MICRO_USD=5000000`, `AI_USER_DAILY_REQUESTS=50`을 직접 넣습니다.
한 사용자가 50회를 모두 호출 상한까지 써도 1.409600 USD이므로 하루 상한 안입니다.
하루 상한은 정산 비용과 진행 중 예약의 합이 상한 미만일 때만 새 예약을 허용합니다. 진행 중 요청은 끝냅니다.
따라서 하루 정산 비용은 상한에 진행 중 요청의 실제 비용을 더한 값까지 갈 수 있습니다. 예약 합계는 상한 + 두 호출 예약 1건(예제 단가 0.028192 USD)까지 갈 수 있습니다.
시간 초과와 취소는 호출 상한을 그대로 청구합니다. 요청 1건이 0.028192 USD이므로 몇 건으로 하루 상한을 소진하지 않습니다.
사용자별 횟수는 예약에 성공한 요청만 셉니다. 한도를 넘은 요청은 제공사를 호출하지 않고 429를 반환합니다.
한도 변경으로 예약 비용을 초기화하지 않습니다.

UID·목표·자료·AI 응답·인증 토큰 원문을 애플리케이션 테이블이나 운영 로그에 저장하지 않습니다. 예외는 사용자가 신고한 제안 글 하나입니다(아래 `ai_suggestion_reports`). 이 글도 로그에는 남기지 않습니다.
Supabase 관리 Auth schema의 익명 계정·세션 정보는 인증에 사용합니다. 목표와 진행 상태는 이 schema에 넣지 않습니다.
역할별 토큰 수는 요청 응답과 아래 `ai_request_metrics`에서 확인합니다.
DB의 예산 행에는 현재 UTC 월·일의 합계와 초과 차단 상태 하나만 저장합니다.
#237에서 다음 익명 운영 기록을 추가했습니다. 이 결정은 #75의 요청 메타데이터 보관 0일을 대체합니다.

| 표 | 내용 | 보관 |
| --- | --- | --- |
| `ai_request_metrics` | 예약한 요청마다 시작 시각·요청 종류·결과·서버 처리 ms·단계별 ms(인증·대기·예약·생성·검사)·실패한 역할과 고정 사유·역할별 입력/출력/thinking 토큰 수·정산 비용 µUSD | 90일 |
| `ai_rejections` | 예약 전에 거절한 요청의 5분 단위 시작 시각·고정 사유·건수 | 90일 |
| `ai_daily_usage` | UTC 날짜·`HMAC-SHA256(AI_USAGE_HASH_KEY, UID)`·예약 횟수·한도 차단 횟수 | 30일 |
| `ai_suggestion_reports` | 신고한 UTC 날짜·제안 종류·고른 이유·신고한 제안 글 | 90일(신고한 날 포함) |
| Supabase가 관리하는 `auth.users`·`auth.sessions` | 익명 계정과 세션 | 마지막 사용 뒤 180일 |

신고 행에는 목표·UID·HMAC·토큰이 없습니다. 누가 신고했는지 알 수 없으므로 계정을 지워도 신고는 기한까지 남습니다. 제안 글에 사용자가 쓴 목표의 표현이 들어 있을 수 있습니다. 읽는 방법은 [운영 runbook](PRODUCTION.md#제안-신고를-읽는다)에 있습니다.
응답 전에 앱의 연결이 끊긴 요청은 결과를 `cancelled`로 남깁니다. 그때 실행 중이던 역할과 그 단계의 경과 ms도 남깁니다.
예약 전에 연결이 끊긴 요청(인증 중이거나 자리를 기다리던 요청)은 어느 표에도 남지 않습니다.
결과가 `started`로 남은 행은 진행 중이거나 서버가 멈춰 끝을 기록하지 못한 요청입니다. 예약을 DB에 확정하는 순간에 연결이 끊긴 요청도 `started`로 남을 수 있습니다. 마이그레이션 0008 이전의 `started`에는 취소된 요청도 있습니다.
정산하지 못한 요청의 비용은 비워 둡니다. 예산은 호출 상한으로 남깁니다. 취소 기록은 예산 정산을 바꾸지 않습니다.
실패 사유는 코드에 정한 이름만 씁니다. 제공사의 오류 본문·모델 출력은 저장하지 않습니다. 지표 기록에 실패해도 요청은 실패하지 않습니다.
HMAC 값은 키가 같으면 기간과 관계없이 같은 사용자를 가리킵니다. 키와 Auth의 UID 목록을 함께 가진 운영자는 값을 UID로 되돌릴 수 있습니다. 익명이 아닌 가명 정보로 다룹니다.
HMAC 키는 서버 환경 파일에만 둡니다. 키를 바꾸면 그날의 사용자별 횟수가 초기화됩니다.
인증 실패·잘못된 요청·동시 요청·용량 초과·예산 차단은 메모리에서 사유별로 세고 1분마다와 정상 종료 때 `ai_rejections`에 더합니다. 거절한 요청마다 DB에 쓰지 않습니다.
DB에 더하지 못한 건수는 다음 차례에 다시 더합니다. 서버가 강제 종료되면 마지막으로 더한 뒤의 건수를 잃습니다. 기존 고정 문구의 운영 로그도 유지합니다.
예약한 요청이 끝날 때마다 `AI request finished` 로그를 한 줄 남깁니다. 지표 번호·요청 종류·결과·실패 사유·단계별 ms만 들어갑니다.
이전 월의 합계와 기한이 지난 운영 기록은 서버 시작과 실행 중 매분 삭제합니다. OFF에서도 삭제를 수행합니다.
API가 멈춰 있으면 매월 1일 timer만 삭제하므로 보관 기간을 최대 약 한 달 넘길 수 있습니다.
새 이미지는 시작 삭제에서 마이그레이션 0006·0008·0009의 표를 사용합니다. 배포 스크립트가 migrate를 먼저 실행해야 OFF에서도 시작합니다.

180일 동안 쓰지 않은 익명 계정은 DB 함수 `smallnext_purge_unused_anonymous_users`(마이그레이션 0010)가 세션과 함께 지웁니다. OFF에서도 지웁니다.
마지막 사용은 `auth.sessions`의 `created_at`·`updated_at`·`refreshed_at` 가운데 가장 늦은 시각입니다. 남은 세션이 없으면 가입한 시각입니다. 익명 계정의 `last_sign_in_at`은 가입한 시각에 머무르므로 이 값만으로 판단하지 않습니다.
앱은 AI 제안이나 제안 신고를 보낼 때 access token이 만료됐거나 곧 만료되면 세션을 갱신합니다. 그래서 기록된 마지막 사용은 실제 마지막 요청보다 토큰 유효 시간(Supabase 기본값 1시간)만큼 이를 수 있습니다.
서버는 시작한 직후와 그 뒤 1시간마다 한 번에 최대 1,000개를 지웁니다. 월 삭제 timer도 같은 삭제를 합니다. 실패하면 오류 로그만 남기고 API 시작과 다른 삭제는 계속합니다.
함수의 owner는 `auth.users`의 조회·삭제 권한과 `auth.sessions`의 조회 권한이 있어야 하고 RLS를 우회해야 합니다. RLS 때문에 세션을 볼 수 없으면 계정을 지우지 않고 실패합니다.
Supabase는 익명 계정을 자동으로 지우지 않는다고 [안내합니다](https://supabase.com/docs/guides/auth/auth-anonymous)(2026-12-24 확인).

계정이 지워진 뒤 돌아온 사용자의 목표와 기록은 기기에 그대로 있습니다. 세션을 갱신하면 Auth가 `refresh_token_not_found`(400)로 거절합니다. [Auth 소스](https://github.com/supabase/auth/blob/513f51435e080d9c41b2844ff1ed007a2b198192/internal/tokens/service.go)에서 2026-12-24에 읽었고, 운영 프로젝트에 요청해 확인하지 않았습니다.
Android는 이 코드나 `session_not_found`·`user_not_found`일 때만 저장한 세션을 버리고, 같은 요청에서 CAPTCHA를 포함한 기존 절차로 새 익명 계정을 만듭니다. 연결 실패, 5xx, 횟수 제한, 저장소 오류, 그 밖의 거절에서는 세션을 남기고 가입하지 않습니다.
iOS는 SDK가 세션을 지우므로 그 요청은 `사용 불가`로 끝나고, 다시 요청하면 새 계정을 만듭니다. 계정 삭제와 제안 신고는 두 앱 모두 새 계정을 만들지 않습니다. 이미 지워진 계정의 세션이면 처음에는 `사용 불가`로 끝나며 세션을 버리고, 다시 누른 삭제는 보낼 계정이 없어 끝납니다.

### 공개 모드 전제

`AI_PUBLIC_ACCESS=1` 전에 Supabase CAPTCHA(Turnstile)와 익명 가입 IP 제한을 켭니다.
익명 계정을 여러 개 만들면 사용자별 한도를 우회해 그날의 상한을 소진할 수 있습니다. 비용은 하루·월 상한으로 막지만 다른 사용자의 이용은 막힙니다.
인증하지 않은 요청의 IP별 속도 제한은 아직 없습니다. 운영 로그는 Compose의 크기 제한(10 MB × 5)으로 디스크 사용을 제한합니다.
배포자는 API가 중지된 때에도 월 경계의 삭제 작업을 실행해야 합니다.
배포 전 월 경계의 스케줄러와 DB 백업 보관 범위를 확인합니다.
월 삭제 바이너리와 호스트 timer 정의를 제공합니다. 실제 서버의 등록·실행은 아직 검증하지 않았습니다.
환경 파일·DB 권한 준비·AI OFF 배포·월 삭제 일정·되돌리기는 [운영 runbook](PRODUCTION.md)을 따릅니다.

## 실제 연결 전에 설정할 값

1. `.env.example`의 사용자용 항목을 로컬 비밀정보 제공 경로에 설정합니다. 기존 `.env`를 덮어쓰지 마십시오.
2. `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`와 실제 허용 UID 목록을 설정합니다. `AI_ALLOWED_SUPABASE_UIDS`는 쉼표로 구분합니다.
3. 비대칭 JWT 서명 키, 익명 인증과 서버 전용 DB 권한을 확인합니다. Data API는 OFF로 유지합니다. DB 비밀번호와 제공사 키를 앱·이미지·Git에 넣지 마십시오.
4. `AI_USAGE_HASH_KEY`에 32자 이상의 임의 값을 넣습니다. 공개 베타에서만 `AI_PUBLIC_ACCESS=1`을 설정합니다.
5. #242의 유료 smoke 승인 때 `claude-haiku-5-5 / xhigh`의 계정 API 접근, 현재 단가와 전송·보관 조건을 확인합니다. `ANTHROPIC_API_KEY`는 서버에만 설정합니다.
6. 확인 근거를 남긴 뒤 `AI_MODEL_CONFIRMED=1`과 `USER_SERVER_AI=1`을 설정하고, 허용 UID만으로 #242의 유료 smoke를 수행합니다. 시험 익명 계정으로 `DELETE /v1/account`가 204로 답하는지, 삭제 뒤 재시도가 `user_not_found`로 끝나는지 확인합니다. 삭제 뒤 Auth 로그에 계정 식별자·IP가 얼마나 남는지도 확인해 처리방침의 보관 기간(인증 감사 기록 24시간, API·데이터베이스 기록 1일)과 다르면 처리방침을 고칩니다. 누적 비용은 3 USD 이하로 유지합니다. smoke 결과와 누적 비용을 #242에 기록한 뒤에만 `AI_PUBLIC_ACCESS=1`을 설정합니다.

`AI_MODEL_CONTEXT_TOKENS`에는 짧은 입력 단가 구간의 상한 100,000을 넣습니다. 다른 값이면 시작을 거부합니다.
`AI_INPUT_MICRO_USD_PER_MILLION`은 짧은 입력의 기본 단가를 사용합니다.
서버는 cache_control을 보내지 않습니다. 그래도 사용량에 캐시 쓰기가 있으면 가장 비싼 1시간 쓰기 단가(기본 입력의 2배)로 정산합니다. 그 비용이 호출 상한을 넘으면 해당 월을 차단합니다.
이때 그 호출은 응답 `usage`에서 빠지고, 지표에는 계산한 비용 대신 호출 상한이 남습니다. 월 합계는 월 상한까지 올라갑니다.
캐시 읽기 할인으로 예산을 줄이지 않습니다. 출력 단가는 reasoning 토큰을 포함합니다.
2026-10-09 공식 모델 문서에서 전체 context 1,000,000·최대 출력 128,000을 확인했습니다.
예제 출력 제한은 thinking을 포함해 8,192입니다.
`xhigh`의 실제 API 출력·시간 제한 적합성은 미확인입니다. [제한 평가](research/haiku-server-ai-evaluation.md)의 결과와 별도로 실제 API 제한을 검증하기 전까지 서버를 OFF로 준비합니다.
2026-12-23에 [공식 단가](https://platform.claude.com/docs/en/about-claude/pricing)를 확인했습니다. 입력 100,000 토큰 이하는 입력 $0.10/MTok과 출력 $0.50/MTok이고, 초과하면 $0.50과 $2.50입니다.
짧은 입력의 두 단가를 최소 예약 단가로 사용합니다.
예제 설정의 두 호출 예약은 0.028192 USD입니다. 이는 API 청구 예상액이 아닙니다.
구성 단가가 이 최소값보다 낮으면 시작을 거부합니다. 가격이 바뀌면 최소값과 확인 기록을 함께 갱신합니다.
필수 값이 없거나 두 호출 예약이 평가 예산보다 크면 서버 시작을 거부합니다.
서버 AI는 `USER_SERVER_AI=1`일 때만 켜집니다. 값이 없거나 다르면 OFF이고, 앱의 피처 플래그는 서버에 영향을 주지 않습니다.
`AI_MODEL_CONFIRMED=1`은 확인 기록을 대신하지 않습니다. 모의 응답으로 API 가용성을 확인했다고 보고하지 마십시오.
TLS·서버 주소·허용 사용자·DB 최소 권한·삭제 스케줄러를 준비하기 전에는 사용자용 서버를 공개하지 마십시오.
제공사 요청은 Anthropic Messages의 단일 user message와 JSON schema 출력입니다.
`tools=[]`, `stream=false`, `service_tier=standard_only`를 지정합니다. cache_control과 사용자 식별 메타데이터를 보내지 않습니다.
OpenAI 전용 `store`·`background` 필드는 보내지 않습니다. 제공사의 보관을 끄는 요청 옵션으로 보고하지 마십시오.
제공사의 실제 보관·학습 사용·전송 조건은 #242의 유료 smoke 승인 때 확인합니다.
응답은 확정 모델·end_turn·assistant text 1개만 허용합니다. thinking 내용은 사용량 외 응답·DB·로그에 남기지 않습니다.
출력 중단·거부·도구 호출은 적용하지 않습니다. 모델 불일치와 캐시를 포함한 입력의 100,000 토큰 초과는 해당 월을 차단합니다.

## iOS 연결

Supabase Swift SDK 2.55.4의 Auth product를 사용합니다.
SDK가 익명 계정·요청 시 토큰 갱신·Keychain 보관을 관리합니다. 앱의 진행 상태는 GRDB에 유지합니다.
설정 오류와 OFF 경로에서는 Auth client를 만들지 않습니다. 동시 익명 로그인은 한 번으로 합칩니다.
취소 뒤 토큰을 반환하지 않습니다. Keychain 읽기·쓰기 오류에서는 인증을 차단합니다. 저장한 세션이 없는 것은 오류가 아니라서 새로 가입합니다.
익명 계정을 유실하면 새 계정을 만들고 허용 UID를 다시 등록할 수 있습니다. 기기의 목표·진행 상태는 유지합니다.
FirebaseCore와 FirebaseCrashlytics는 Crashlytics에만 유지합니다. Analytics와 FirebaseAuth는 앱에 연결하지 않습니다.
서버 401 뒤에는 같은 AI 요청을 자동 재전송하지 않습니다.
`user_server_ai`가 ON이면 앱은 AI에 보내는 버튼을 동의 없이 처음 누를 때 시트로 목표·자료를 Anthropic에 보내는 동의를 받습니다(App Review 5.1.2(i)). 앱을 열 때는 묻지 않습니다. 앱이 받는 동의는 이것 하나입니다.
동의하면 누른 버튼의 요청을 한 번 보냅니다. `나중에`를 누르거나 시트를 닫으면 아무것도 보내지 않고 입력은 그대로 둡니다. 다음에 누르면 다시 묻습니다.
시트의 `보내는 것`은 요청 본문의 항목과 맞아야 합니다. 요청에 사용자 입력 항목을 더하면 두 앱의 시트 문구와 처리방침도 고칩니다.
동의가 없으면 공급자가 요청마다 전송을 막습니다. 가입이나 토큰 갱신을 기다리는 동안 철회할 수 있어, 토큰을 받은 뒤 보내기 직전에도 다시 확인합니다. `완료`와 실행 화면의 `나중에`는 기기에 저장하고, 이어지는 제안만 막습니다.
`목표` 시트의 `AI와 내 정보`에서 동의를 철회해도 목표와 기록은 계속 볼 수 있습니다.
`제안 신고`는 동의한 동안만 보이고, 보내기 직전에 동의를 다시 확인합니다. 철회하면 아무것도 보내지 않기로 했기 때문입니다. 이미 있는 익명 세션만 쓰며, 세션이 없으면 가입이나 CAPTCHA 없이 실패로 끝납니다. 완료 조건은 사용자가 고친 글이 아니라 AI가 보낸 글을 보냅니다. 두 앱이 같습니다.
같은 곳에서 기기에 목표나 작성 중인 입력이 있을 때 '이 기기의 목표와 기록 삭제'로 모두 지울 수 있습니다. 동의 여부와 관계없습니다. 지워도 동의 상태는 바꾸지 않습니다.
Keychain에 익명 세션이 있으면 같은 버튼이 '목표·기록과 익명 계정 삭제'가 되어 기기 기록을 먼저 지운 뒤 `DELETE /v1/account`를 보냅니다. 세션이 없으면 계정을 새로 만들지 않습니다.
서버 삭제가 성공한 뒤에만 기기의 세션을 지웁니다. 이미 지워진 계정의 만료된 세션은 [예외](#비용과-보관)입니다. 실패하면 버튼이 남아 다시 시도할 수 있습니다.
204 응답을 잃은 뒤 다시 시도하면 서버가 401로 답합니다. 앱은 Auth가 `user_not_found`로 계정이 없다고 확인할 때만 삭제된 것으로 봅니다.
Keychain의 세션을 읽지 못하면 삭제를 실패로 알립니다. 계정을 지우지 않고 성공으로 표시하지 않습니다.
`목표` 시트와 동의 시트는 `SMALLNEXT_PRIVACY_POLICY_URL`의 처리방침을 엽니다.
`apps/ios/Resources`의 AppIcon은 직접 그린 임시 자산입니다. 최종 아이콘은 사람이 확정합니다. `PrivacyInfo.xcprivacy`와 앱 개인정보 라벨은 처리방침과 함께 사람이 확인합니다.
`apps/ios/Config/Local.xcconfig.example`을 운영 준비에는 `Local.Release.xcconfig`로 복사합니다.
개발용 설정은 같은 폴더의 `Local.Debug.xcconfig`로 분리합니다. 운영 설정을 개발 파일에 복사하지 마십시오.
실제 파일은 Git에서 제외합니다. 저장소에는 값 없는 예시 파일만 유지합니다.
다음 Xcode build settings에 Supabase의 공개 client 설정을 넣습니다.
서버의 제공사 키·DB 비밀번호·Supabase secret key는 이 설정에 넣지 않습니다.

| 설정 | 값 |
| --- | --- |
| `SMALLNEXT_API_BASE_URL` | 경로·쿼리·사용자 정보가 없는 HTTPS 서버 원점 |
| `SMALLNEXT_SUPABASE_URL` | 경로·쿼리·사용자 정보가 없는 HTTPS 프로젝트 원점 |
| `SMALLNEXT_SUPABASE_PUBLISHABLE_KEY` | `sb_publishable_` 공개 key; secret key는 사용하지 않음 |
| `SMALLNEXT_PRIVACY_POLICY_URL` | 사용자 정보가 없는 HTTPS 개인정보 처리방침 페이지; 없으면 서버 AI를 `사용 불가`로 둠 |

선택적인 `SMALLNEXT_FIREBASE_*` 설정은 Crashlytics에만 사용합니다. 인증 설정과 분리합니다.
Android는 같은 이름을 Git 밖 Gradle 속성으로 받습니다. CAPTCHA 두 값(`SMALLNEXT_AUTH_CAPTCHA_URL`, `SMALLNEXT_TURNSTILE_SITE_KEY`)도 iOS와 같은 검사로 받고, 신규 익명 가입에만 CAPTCHA 화면을 엽니다. 설정 방법과 `android_server_ai` 동작은 [개발 환경](DEVELOPMENT.md#android)에 있습니다.

URL 설정의 `https://`는 xcconfig에서 `https:/$()/`로 씁니다.
xcconfig는 `//` 뒤를 주석으로 처리합니다. `$()`는 빌드 때 빈 문자열로 확장됩니다.
다른 값에는 따옴표·줄바꿈·build setting 확장을 넣지 않습니다.
`Config/Debug.xcconfig`와 `Config/Release.xcconfig`가 각각 해당 로컬 파일만 읽습니다.
공통 `Local.xcconfig`는 더 이상 읽지 않습니다. 이전 값을 필요한 환경 파일로 직접 옮깁니다.
로컬 파일이 없어도 Debug·Release·CI 빌드는 성공합니다.
로컬 설정은 기능 플래그를 켜지 않습니다. 모든 기능 플래그 기본값은 OFF로 유지합니다.
Release는 기존 `Config/Release.plist`를 사용합니다. Debug의 평문 HTTP·로컬 네트워크 예외를 포함하지 않습니다.

Debug에서만 `-user_server_ai YES`로 로컬 ON을 지정할 수 있습니다.
서버 주소만 `-server_ai_url https://...`로 바꿀 수 있습니다. 평문 HTTP는 거부합니다.
설정이 없거나 잘못되면 `사용 불가`를 반환합니다. 개발 CLI 공급자로 자동 전환하지 않습니다.
OFF에서는 기존 Debug 개발 공급자·고정 공급자와 Release 사용 불가 경로를 유지합니다.
`ios_core_flow`도 별도로 ON이어야 현재 행동 화면을 사용할 수 있습니다.
홈에서 실행 인자 없이 재실행하면 Debug ON 인자가 유지되지 않을 수 있습니다. 검증 시 같은 실행 인자를 유지하십시오.

## 검사

```sh
make api-check api-spec-check
make api-test-db
make ios-check IOS_SIMULATOR='iPhone 18 Pro'
```

일반 API 검사는 실제 프로젝트·UID·토큰·키를 사용하지 않습니다.
DB 검사는 `TEST_DATABASE_URL`의 격리 schema에서 HTTP 경계를 검증합니다.
합성 RSA·EC 키, Supabase JWKS·계정 응답·세션 상태·제공사 응답을 사용합니다.
정상·거부·불확실·잘못된 구조·위조 토큰·철회·예산 경합·재시작·취소를 확인합니다.
생성 결정 7필드(검사 전용 `facts`·`reduction` 포함)와 검사 결정 3필드를 공개 응답으로 변환합니다. 공개 `proposal`은 9필드이며 두 검사 전용 칸을 담지 않습니다. 남은 작업·완료 ID와 두 미완료 플래그는 서버가 보존합니다.
`smaller`의 `need_info`만 질문 검사 지침을 사용합니다. 다섯 기준과 최종 보존 검사를 유지합니다.
결정 원문의 구문·중복 키를 먼저 검사합니다. 이어 schema·타입·필수 필드·추가 필드를 검사합니다.
진단 기록에는 역할·고정 오류 분류·허용 필드 이름만 남깁니다. 모델 원문은 남기지 않습니다.
이 계약은 모의 Messages 전송에서 검증합니다. 실제 공급자의 schema 지원과 품질·응답 시간은 이 검사로 증명하지 않습니다.
앱 공급자 검사는 인증·전송 오류에서 재시도하지 않는지와 기존 후보 매핑을 확인합니다.
실제 앱·서버의 인증 연결·운영 DB 권한·API 청구·배포·실기기 검사는 별도로 남깁니다.

## Supabase Free 연결 확인과 남은 조건

2026-10-15에 Free 프로젝트·익명 인증·Data API OFF·자동 RLS ON을 확인했습니다.
실제 DB에서 TLS `SELECT 1`과 마이그레이션 0001~0004 적용을 확인했습니다.
이 DB에 연결한 로컬 Rust API의 AI OFF 응답은 `/health` 200·`/ready` 200·AI 경로 404였습니다.
클라이언트 세 역할의 앱 테이블 CRUD와 인증 확인 함수 실행 권한이 없음을 확인했습니다.
실제 익명 계정 생성·현재 사용자 조회·DB 세션 활성 판정을 확인했습니다. 로그아웃 뒤 DB 함수는 비활성으로 판정했습니다.
시험 익명 계정 1개는 남아 있습니다. 시험 세션은 로그아웃했습니다.
이 결과는 실제 서버 배포·iOS 실기기·AI ON 전체 경로를 증명하지 않습니다.
#162 전체 wizard 실행과 #164 배포는 보류합니다.
2026-10-16에 SSL 강제 ON·공식 CA를 사용하는 `verify-full` 연결·비암호화 접속 거부를 확인했습니다.
Email 인증은 OFF로 저장했습니다. 익명 인증과 IP당 시간당 30회 제한은 유지했습니다.
관리자 MFA 등록을 확인했습니다. 마이그레이션 0005와 runtime·backup의 별도 LOGIN을 적용했습니다.
runtime과 backup의 허용 권한 및 auth 테이블 직접 접근 차단을 확인했습니다.
읽기 전용 예산 백업을 Mac의 Git 밖 폴더에 암호화했습니다. 격리한 로컬 PostgreSQL에서 복원을 검사했습니다.
복원 뒤 현재 UTC 월은 차단 상태를 유지합니다. 복구 키의 별도 안전한 복사본은 사람이 보관해야 합니다.
자동 백업·만료·실패 알림·RPO/RTO의 실제 운영 검증은 아직 수행하지 않았습니다.
도메인 준비 후 CAPTCHA를 실제 검증하고 켭니다. 운영 IP 제한은 #164 전에 적용합니다.
확정한 백업 조건과 역할별 파일 경로는 [운영 runbook](PRODUCTION.md)을 따릅니다.
2026-11-02에 마이그레이션 0007의 함수를 실제 DB의 transaction 안에서 만들고 남은 시험 익명 계정에 실행한 뒤 ROLLBACK했습니다.
schema owner `postgres`는 `auth.users` 삭제 권한이 있습니다. 함수는 TRUE를 반환했고, 계정과 이 시험에서 넣은 세션이 함께 지워졌습니다.
존재하지 않는 계정에는 FALSE를 반환했습니다. 영구 계정을 지우지 않는 조건은 실제 DB에 영구 계정이 없어 합성 DB 테스트로만 확인했습니다. `authenticated`는 실행 권한이 없고 `smallnext_api`는 있습니다.
`postgres`가 `smallnext_api`로 전환할 수 없어 함수 호출은 owner로 했습니다. 실제 API 연결로 호출하는 확인은 활성화 smoke에 남깁니다.
ROLLBACK 뒤 익명 계정 수(1)·마이그레이션 기록(0005까지)은 그대로이고 함수는 남지 않았습니다. `_sqlx_migrations`의 owner도 `postgres`입니다.
`auth.audit_log_entries`는 비어 있었습니다. Auth 감사 기록이 표가 아닌 로그에 남는지는 확인하지 않았습니다.
[Supabase Auth 소스](https://github.com/supabase/auth/blob/a7e97d665b9ea03853edb66d014bcde323f7894b/internal/api/auth.go)는 JWT의 사용자를 세션보다 먼저 조회하므로, 지운 계정의 토큰에는 `user_not_found`(403)로 답합니다. [Auth 마이그레이션](https://github.com/supabase/auth/tree/a7e97d665b9ea03853edb66d014bcde323f7894b/migrations)의 외래 키로 세션·refresh token·identity·MFA·일회용 토큰이 함께 지워집니다. 이 두 가지는 2026-11-02의 소스에서 읽었고, 운영 프로젝트의 Auth 버전에 요청해 확인하지 않았습니다.

## 공식 계약

- [Supabase JWT와 JWKS](https://supabase.com/docs/guides/auth/jwts)
- [Supabase 익명 인증](https://supabase.com/docs/guides/auth/auth-anonymous)
- [Supabase 세션](https://supabase.com/docs/guides/auth/sessions)
- [Anthropic Messages 요청·응답·사용량](https://platform.claude.com/docs/en/api/messages/create)
- [Haiku 5.5 모델·가격·한도](https://platform.claude.com/docs/en/models/haiku-5-5/overview)
- [추론 강도](https://platform.claude.com/docs/en/build-with-claude/effort)
- [JSON schema 출력과 지원 범위](https://platform.claude.com/docs/en/build-with-claude/structured-outputs)

검사 schema의 숫자 범위는 Messages API가 지원하는 정수 enum으로 전송합니다.
원래 검사 기준 1~5의 의미와 서버의 `validate_check`는 유지합니다.
