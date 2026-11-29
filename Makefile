SHELL := /bin/bash
# A global RUSTUP_TOOLCHAIN (e.g. mise's stable) overrides rust-toolchain.toml; drop it so the pinned toolchain is used.
unexport RUSTUP_TOOLCHAIN
API_MANIFEST := services/api/Cargo.toml
COMPOSE := docker compose --env-file .env -f infra/dev/compose.yaml

.PHONY: dev-db dev-db-stop api api-check api-test-db api-spec api-spec-check ios-check android-check android-device-check android-sdk android-avd api-setup repository-check api-image-build api-image-check api-production-check check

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

android-device-check:
	python3 scripts/environment.py android
	# TEMP-DIAGNOSTIC: 복원한 Gradle 캐시에 기기 테스트 의존성이 다 들어 있는지 --offline으로 확인하고, 이어서 온라인으로 한 번 돌린다. 병합 전에 되돌린다.
	cd apps/android && failed=0; echo "== offline pass =="; ./gradlew --offline --no-daemon --parallel --build-cache connectedDebugAndroidTest || echo "OFFLINE-PASS-FAILED"; echo "== online pass =="; ./gradlew --no-daemon --parallel --build-cache connectedDebugAndroidTest || failed=1; exit $$failed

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
