SHELL := /bin/bash
# A global RUSTUP_TOOLCHAIN (e.g. mise's stable) overrides rust-toolchain.toml; drop it so the pinned toolchain is used.
unexport RUSTUP_TOOLCHAIN
API_MANIFEST := services/api/Cargo.toml
COMPOSE := docker compose --env-file .env -f infra/dev/compose.yaml

.PHONY: dev-db dev-db-stop api api-check api-test-db api-spec api-spec-check ios-check android-check android-device-build android-device-check android-verification-update android-sdk android-avd api-setup repository-check api-image-build api-image-check api-production-check check

api-setup:
	python3 scripts/environment.py rust-install

android-sdk:
	python3 scripts/environment.py android-install

android-avd:
	python3 scripts/environment.py android-avd

dev-db:
	$(COMPOSE) up -d --wait

dev-db-stop:
	$(COMPOSE) stop

api:
	set -a; source .env; set +a; cargo run --locked --manifest-path $(API_MANIFEST) --bin smallnext-api

api-check:
	python3 scripts/environment.py rust
	cargo fmt --manifest-path $(API_MANIFEST) --all -- --check
	cargo clippy --locked --manifest-path $(API_MANIFEST) --all-targets -- -D warnings
	cargo test --locked --manifest-path $(API_MANIFEST)

api-test-db:
	set -eu; if [ -z "$${TEST_DATABASE_URL:-}" ]; then set -a; source .env; set +a; export TEST_DATABASE_URL="$$DATABASE_URL"; fi; \
	cargo test --locked --manifest-path $(API_MANIFEST) --test database -- --ignored; \
	cargo test --locked --manifest-path $(API_MANIFEST) --test supabase_auth_boundary -- --ignored; \
	cargo test --locked --manifest-path $(API_MANIFEST) --test database_capabilities -- --ignored; \
	cargo test --locked --manifest-path $(API_MANIFEST) --lib user_ai -- --ignored

api-spec:
	cargo run --quiet --locked --manifest-path $(API_MANIFEST) --bin export-openapi > contracts/openapi.json

api-spec-check:
	python3 scripts/check_api_spec.py

ios-check:
	bash scripts/check_ios.sh

android-check:
	python3 scripts/environment.py android
	cd apps/android && ./gradlew --no-daemon --parallel --build-cache assembleDebug assembleDebugAndroidTest lintDebug testDebugUnitTest

android-device-build:
	python3 scripts/environment.py android
	cd apps/android && ./gradlew --no-daemon --parallel --build-cache assembleDebugAndroidTest

android-device-check:
	python3 scripts/environment.py android
	cd apps/android && ./gradlew --no-daemon --parallel --build-cache connectedDebugAndroidTest

# 의존성을 바꾼 뒤 gradle/verification-metadata.xml을 다시 만든다.
# 빈 Gradle 홈(-g)에서 돌려야 한다. 홈에 이미 받은 파일이 있으면 Gradle이 그 항목을 기록하지 않아서 캐시 없는 CI(CodeQL)가 실패한다(#365).
# CI가 해석하는 작업을 모두 돌려야 빠지는 항목이 없다(기기 테스트 의존성 포함이라 에뮬레이터가 필요하다).
android-verification-update:
	python3 scripts/environment.py android
	set -eu; home="$$(mktemp -d)"; trap 'rm -rf "$$home"' EXIT; \
	cd apps/android && ./gradlew -g "$$home" --no-daemon --no-build-cache --rerun-tasks --continue --write-verification-metadata sha256 assembleDebug assembleDebugAndroidTest lintDebug testDebugUnitTest connectedDebugAndroidTest

api-image-build:
	docker buildx build --load --progress plain --file services/api/Dockerfile --tag smallnext-api:ci $(IMAGE_BUILD_ARGS) .

api-image-check:
	test "$$(docker run --rm --entrypoint id smallnext-api:ci -u)" = 10001
	docker compose --env-file .env.example -f infra/dev/compose.yaml config --quiet
	API_DOMAIN=api.example.invalid DATABASE_URL=postgres://example:example@database.invalid/smallnext docker compose -f infra/production/compose.yaml config --quiet
	$(MAKE) api-production-check

api-production-check:
	python3 scripts/check_production_compose.py --image smallnext-api:ci --check-purge --check-deploy

repository-check:
	python3 scripts/check_repository.py
	python3 -m unittest discover -s scripts -p 'test_*.py'
	git diff --check

check: repository-check api-check api-spec-check
