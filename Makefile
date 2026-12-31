.PHONY: help lint dev-check test-scripts infra infra-down proto openapi web server node node-dist db-sync build verify testlab-up testlab-down testlab-rebuild testlab-verify

help:
	@echo "make dev-check      检查本机 JDK 21、Maven、Go、Node.js、Docker、protoc 版本"
	@echo "make lint           前端 ESLint 与类型检查、Java Checkstyle、Go vet 与 gofmt"
	@echo "make build          打包前端、控制台服务、节点、db-sync"
	@echo "make verify         全部构建与测试（与 CI 的构建、测试阶段一致）"
	@echo "make infra          启动依赖服务（PostgreSQL、Redis、MinIO）"
	@echo "make proto          生成 Go 协议代码（node 构建、lint、verify 会自动执行；Java 由 mvn 生成）"
	@echo "make openapi        导出 docs/api/openapi.json 并生成前端类型"
	@echo "make test-scripts   运行开发脚本与测试环境拓扑测试"
	@echo "make infra-down     停止依赖服务"
	@echo "make testlab-up     启动测试环境（Linux 70 台容器池 + 二级跳板机 + 验收夹具）"
	@echo "make testlab-down   停止并清理测试环境"
	@echo "make testlab-rebuild 一键重建并验证测试环境"
	@echo "make testlab-verify 验证测试环境容器、SSH、跳板链路与夹具"
	@echo "make web            安装依赖并打包前端"
	@echo "make server         打包控制台服务"
	@echo "make node           编译节点与 Agent"
	@echo "make node-dist      交叉编译随控制台分发的节点安装包（linux amd64/arm64、Windows amd64 Agent）"
	@echo "make db-sync        打包 db-sync"

dev-check:
	@bash scripts/dev-check.sh

lint: proto
	cd web && npm run lint && npm run typecheck
	cd server && mvn -B -q checkstyle:check
	cd node && go vet ./...
	@cd node && out=$$(gofmt -l .); if [ -n "$$out" ]; then echo "以下文件需要 gofmt："; echo "$$out"; exit 1; fi

test-scripts:
	@bash scripts/test/dev-check_test.sh
	@bash scripts/test/provisioning-compose_test.sh
	@python3 -m unittest discover -s deploy/testlab/tests -p 'test_*.py'

infra:
	docker compose -f deploy/compose/docker-compose.infra.yml up -d

infra-down:
	docker compose -f deploy/compose/docker-compose.infra.yml down

testlab-up:
	@bash deploy/testlab/up.sh

testlab-down:
	@bash deploy/testlab/down.sh

testlab-rebuild:
	@bash deploy/testlab/rebuild.sh

testlab-verify:
	@bash deploy/testlab/verify.sh

proto:
	@if [ "$(CMA_SKIP_PROTO)" = "1" ]; then echo "跳过协议生成（CMA_SKIP_PROTO=1，使用已有生成代码）"; exit 0; fi
	@mkdir -p node/internal/pb
	protoc -I proto --go_out=node --go_opt=module=cma/node --go-grpc_out=node --go-grpc_opt=module=cma/node proto/cma/node/v1/node.proto

openapi:
	cd server && mvn -B -q -pl cma-app -am test -Dtest=OpenApiExportTest -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false -Dopenapi.output=$(CURDIR)/docs/api/openapi.json
	cd web && npm run gen:api

web:
	cd web && npm install && npm run build

server:
	cd server && mvn -B package

node: proto
	cd node && CGO_ENABLED=0 go build -o bin/cma-node ./cmd/cma-node && CGO_ENABLED=0 go build -o bin/cma-agent ./cmd/cma-agent

node-dist: proto
	@mkdir -p server/node-dist
	cd node && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o ../server/node-dist/cma-node-linux-amd64 ./cmd/cma-node
	cd node && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -o ../server/node-dist/cma-node-linux-arm64 ./cmd/cma-node
	cd node && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o ../server/node-dist/cma-agent-linux-amd64 ./cmd/cma-agent
	cd node && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -o ../server/node-dist/cma-agent-linux-arm64 ./cmd/cma-agent
	cd node && CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -o ../server/node-dist/cma-agent-windows-amd64.exe ./cmd/cma-agent

db-sync:
	cd db-sync && mvn -B package

build: web server node db-sync

verify: dev-check test-scripts proto
	cd web && npm ci && npm run build && npm run test
	cd server && mvn -B clean verify
	cd node && go vet ./... && go test ./...
	cd db-sync && mvn -B clean package
