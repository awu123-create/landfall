ifeq ($(OS),Windows_NT)
	ifeq ($(findstring sh,$(notdir $(SHELL))),sh)
		MVNW := ./mvnw.cmd
	else
		MVNW := .\mvnw.cmd
	endif
	PYTHON := python
else
	MVNW := ./mvnw
	PYTHON := python3
endif

.PHONY: help setup-hooks up infra-up down reset seed smoke verify backend-run backend-fmt backend-style-check backend-test backend-verify backend-it openapi-export frontend-install frontend-api frontend-fmt frontend-style-check frontend-verify check-contract check worker worker-logs

help:
	@echo "Landfall commands:"
	@echo "  make setup-hooks          Install pre-commit git hooks"
	@echo "  make up                   Wipe volumes, build and start full stack fresh (PG + Redis + MinIO + backend + web-user + web-admin)"
	@echo "  make infra-up             Start only PG + Redis + MinIO (keep volumes; auto-rebuild if .env credentials mismatch)"
	@echo "  make down                 Stop Docker Compose services and remove volumes"
	@echo "  make seed                 Inject deterministic demo data via real HTTP APIs + presigned uploads"
	@echo "  make smoke                Run full-stack black-box E2E smoke verification"
	@echo "  make verify               Wipe volumes, bring up full stack + worker, inject seed, and run E2E smoke tests"
	@echo "  make reset                Same as a fresh 'make up' plus demo seed injection"
	@echo "  make backend-run          Start Spring Boot backend on host"
	@echo "  make backend-fmt          Apply Spotless Java formatting"
	@echo "  make backend-style-check  Run Spotless check + Checkstyle"
	@echo "  make backend-test         Run container-free unit, WebMvc & ArchUnit tests"
	@echo "  make backend-verify       Full fast backend gate (unit test, package, spotless, checkstyle)"
	@echo "  make backend-it           Run real PostgreSQL 16 + Redis 7 + MinIO integration & stateful fuzz tests (*IT)"
	@echo "  make openapi-export       Export canonical OpenAPI 3.1 contract without Docker"
	@echo "  make frontend-install     Install frontend pnpm workspace dependencies"
	@echo "  make frontend-api         Regenerate @landfall/shared Orval client from openapi.json"
	@echo "  make frontend-fmt         Apply oxfmt formatting across frontend workspace"
	@echo "  make frontend-style-check Run oxfmt check + oxlint across frontend workspace"
	@echo "  make frontend-verify      Full frontend gate (oxfmt, oxlint, vue-tsc, vitest, vite build)"
	@echo "  make check-contract       Export OpenAPI + regenerate client and fail on working-tree or untracked drift"
	@echo "  make check                Run backend-verify + check-contract + frontend-verify"

setup-hooks:
	pre-commit install --install-hooks

# 全栈启动/验证一律先清卷，杜绝旧数据卷残留（旧密码、旧 schema、脏种子/会话数据）干扰。
up:
	docker compose --profile worker down -v --remove-orphans
	docker compose up -d --build --wait

infra-up:
	$(PYTHON) scripts/ensure_infra.py

down:
	docker compose --profile worker down -v --remove-orphans

# .env 只用于判断「是否已配置」：清洗掉 CR、空白与引号后再判空。
# 实际取值一律交给 docker compose 自己解析 .env（它会正确处理引号/CRLF/注释），
# 这里绝不把读到的值回灌成环境变量，否则会与 make up 启动的后端密钥失配。
worker:
	@token="$${MEDIA_WORKER_TOKEN:-$$(grep -E '^[[:space:]]*MEDIA_WORKER_TOKEN=' .env 2>/dev/null | tail -n 1 | cut -d= -f2- | tr -d "\r\t \"'")}"; \
	if [ -z "$$token" ]; then echo "MEDIA_WORKER_TOKEN 未配置：在项目根 .env 写入 MEDIA_WORKER_TOKEN=...，或用 MEDIA_WORKER_TOKEN=... make worker" >&2; exit 2; fi; \
	docker compose --profile worker up -d --build media-worker

worker-logs:
	docker compose --profile worker logs -f media-worker

seed:
	$(PYTHON) scripts/seed.py

smoke:
	$(PYTHON) tests/smoke/smoke.py $(SMOKE_FLAGS)

verify:
	@token="$${MEDIA_WORKER_TOKEN:-$$(grep -E '^[[:space:]]*MEDIA_WORKER_TOKEN=' .env 2>/dev/null | tail -n 1 | cut -d= -f2- | tr -d "\r\t \"'")}"; \
	if [ -z "$$token" ]; then export MEDIA_WORKER_TOKEN="local-verify-worker-token-0123456789abcdef"; fi; \
	$(MAKE) up && \
	docker compose --profile worker up -d --build --wait media-worker && \
	$(PYTHON) scripts/seed.py && \
	$(PYTHON) tests/smoke/smoke.py --require-hls

reset:
	$(MAKE) up
	$(PYTHON) scripts/seed.py

backend-run:
	cd backend && $(MVNW) spring-boot:run

backend-fmt:
	cd backend && $(MVNW) -B spotless:apply

backend-style-check:
	cd backend && $(MVNW) -B spotless:check checkstyle:check

backend-test:
	cd backend && $(MVNW) -B test

backend-verify:
	cd backend && $(MVNW) -B verify

backend-it:
	cd backend && $(MVNW) -B test-compile failsafe:integration-test failsafe:verify

openapi-export:
	cd backend && $(MVNW) -B test -Dtest=OpenApiContractExportTest -Dlandfall.openapi.output=../frontend/packages/shared/openapi.json

frontend-install:
	cd frontend && pnpm install

frontend-api:
	cd frontend && pnpm api:generate

frontend-fmt:
	cd frontend && pnpm format

frontend-style-check:
	cd frontend && pnpm format:check && pnpm lint

frontend-verify:
	cd frontend && pnpm verify

check-contract: openapi-export frontend-api
	git diff --exit-code -- frontend/packages/shared/openapi.json frontend/packages/shared/src/api/generated frontend/packages/shared/src/mocks/generated
	$(PYTHON) -c "import subprocess, sys; out = subprocess.check_output(['git', 'ls-files', '--others', '--exclude-standard', '--', 'frontend/packages/shared/openapi.json', 'frontend/packages/shared/src/api/generated', 'frontend/packages/shared/src/mocks/generated'], text=True).strip(); (print('Untracked generated contract files:\n' + out, file=sys.stderr), sys.exit(1)) if out else None"

check:
	$(MAKE) backend-verify
	$(MAKE) check-contract
	$(MAKE) frontend-verify
