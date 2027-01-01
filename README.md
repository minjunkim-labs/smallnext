# Smallnext

큰 목표를 지금 실행할 수 있는 작은 다음 행동으로 바꾸는 플래너입니다.

개발 중인 상업용 앱입니다. 아직 출시하지 않았습니다. 기능과 화면은 변경될 수 있습니다.

## 현재 상태

iOS와 Android에 같은 목표·행동 흐름과 로컬 저장을 구현했습니다. 화면은 반딧불이 병 판([DESIGN](docs/DESIGN.md))입니다. 기능 플래그의 기본값은 iOS(`ios_core_flow`)가 ON, Android(`android_core_flow`)가 OFF입니다.

- 목표 입력에서 `첫 행동 받기`를 누르고 `이러면 끝난 걸까요?`에서 완료 조건을 정한 뒤 `이대로 시작`합니다.
- 실행 화면에는 머리줄의 `목표`와 `N개 완료`, 반딧불이 병, 행동 글 하나, `약 N분`·`끝나면 <완료 조건>`, 하단 막대의 `완료`·`더 작게`·`나중에`가 있습니다.
- 대상 설명·자료·결과 메모는 `설명·메모` 시트에, 목표 선택·문구 수정·`나중에 할 행동`·`중단`·`삭제`는 `목표` 시트에, `AI 전송 동의 철회`·기록과 계정 삭제는 그 시트의 `AI와 내 정보`에 있습니다.
- 버튼마다의 결과는 [기능 지도](docs/feature-map.md#화면과-결과)에 있습니다. 실제 기기 확인 절차와 남은 범위는 [iOS 실기기 검증](docs/IOS_DEVICE_VALIDATION.md)에 있습니다.

Rust API, 개발 DB와 CI 구성도 있습니다.
공통 작업 지침과 에이전트 리뷰 워크플로도 저장소에서 관리합니다.
개발 전용 AI 실행기는 기존 ChatGPT 구독으로 생성과 의미 검사를 수행합니다.
실행 방법은 [개발 환경과 실행](docs/DEVELOPMENT.md#개발-전용-ai)에 있습니다.
사용자용 서버 AI와 Supabase 익명 인증 경로를 추가했습니다. 기본값은 iOS 앱이 ON, Android 앱과 서버가 OFF입니다.
설정과 검증 범위는 [서버 AI](docs/SERVER_AI.md)에 있습니다.
DB·인증의 선택 이유는 [Supabase 선택 ADR](docs/adr/0002-supabase-database-and-auth.md)에 있습니다.
Supabase Free의 DB·인증 연결을 로컬에서 확인했습니다.
실제 서버·앱의 전체 인증 경로, 유료 API, 기기 간 동기화와 운영 배포는 아직 검증하지 않았습니다.
iOS·Android Crashlytics를 연결했습니다. 기본값은 ON이고, 앱이 꺼진 뒤 사용자가 보내기로 고른 오류 기록만 보냅니다. 핵심 흐름과 서버 AI가 꺼져 있거나 Firebase 설정이 없는 빌드에서는 동작하지 않습니다. Android의 콘솔 수신은 아직 확인하지 않았습니다.
실행 방법과 검증 경계는 [Crashlytics](docs/CRASHLYTICS.md)에 있습니다.

## 제품 방향

- 사용자가 최종 목표를 입력합니다.
- 실행 화면에는 현재 행동 하나를 표시합니다.
- 현재 행동이 어려우면 더 작은 행동으로 나눕니다.
- 완료한 행동을 기록하고 다음 행동을 제시합니다.
- 최종 목표와 완료 이력은 앱이 보존합니다.

Smallnext는 '작은 다음 행동'을 나타내는 작업 이름입니다.
공식 출시 이름과 상표 검토는 별도로 결정합니다.

## 시작하기

1. [공통 작업 지침](AGENTS.md)을 읽습니다. Claude Code와 Cursor는 모두 `AGENTS.md`를 직접 읽습니다.
2. [개발 환경과 실행](docs/DEVELOPMENT.md)에 따라 필요한 프로젝트를 실행합니다.
3. [결정 지도 #2](https://github.com/minjunkim-labs/smallnext/issues/2)에서 확정 답과 다음 질문을 확인합니다.
4. [협업 규칙](docs/WORKFLOW.md)에 따라 짧은 브랜치와 작은 PR을 사용합니다.

기본 검사는 Python 3 표준 라이브러리만 사용합니다.

```sh
python3 scripts/check_repository.py
python3 -m unittest discover -s scripts -p 'test_*.py'
```

이 검사는 저장소 파일의 기본 상태를 확인합니다. 앱의 작동이나 AI 품질을 증명하지 않습니다.

## 문서

| 문서 | 기준 정보 |
| --- | --- |
| [AGENTS](AGENTS.md) | 모든 AI 에이전트의 작업과 리뷰 지침 |
| [WORKFLOW](docs/WORKFLOW.md) | trunk-based 개발, 이름, Issue·PR, 피처 플래그 |
| [DEVELOPMENT](docs/DEVELOPMENT.md) | 플랫폼별 개발 환경과 실행 명령 |
| [CI](docs/CI.md) | 캐시, 병렬 실행, 변경 범위에 따른 검사 선택 |
| [SETUP_VALIDATION](docs/SETUP_VALIDATION.md) | 초기 앱·API 셋업의 검증 범위와 근거 |
| [REPOSITORY_SETUP](docs/REPOSITORY_SETUP.md) | 자동화, 계정 연결, 현재 제한과 실행 증거 |
| [GLOSSARY](GLOSSARY.md) | 진행 상태, 입력 초안, 완료·보류·중단·삭제의 용어 |
| [PRODUCT](docs/PRODUCT.md) · [DECISIONS](docs/DECISIONS.md) | 제품 가설과 미결정 항목. 확정 답은 해당 Issue |
| [DESIGN](docs/DESIGN.md) | 화면의 색·글꼴·구성·문구·모션·아이콘 기준 |
| [STORE_LISTING](docs/STORE_LISTING.md) | App Store와 Play에 넣을 소개 글, 이미지 목록, 개인정보·연령 양식의 답 초안 |
| [AI 연결 연구](docs/research/ai-connections.md) · [모바일 모션 연구](docs/research/mobile-motion.md) | 2026-10-03의 조사 기록과 출처. 현재 설정과 확정 결정은 각 문서가 연결한 기준 문서와 Issue |
| [SECURITY](SECURITY.md) | 비밀정보 처리와 비공개 문제 보고 |
| [CONTRIBUTING](CONTRIBUTING.md) | 기여를 시작할 때 확인할 기준 문서 |

작업 절차를 별도 문서에 복제하지 않습니다. 앱 셋업 문서는 실행·CI·검증 근거만 관리합니다.

## 저작권과 사용 조건

Copyright © 2026 김민준. All rights reserved.

자체 코드와 콘텐츠에는 모든 권리를 유보합니다. 별도의 재사용 라이선스를 제공하지 않습니다.
소스 공개는 제품 출시·판매, 수정·재배포 등 외부 재사용을 허락하는 의미가 아닙니다.
GitHub 약관에서 허용하는 열람·fork와 적용 법률의 예외는 유지됩니다.
상세 조건은 [COPYRIGHT](COPYRIGHT.md), 외부 구성 요소의 조건은 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES.md)를 참조합니다.
