#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../deploy/compose"
export CMA_VERSION=check DB_HOST=db REDIS_HOST=redis MINIO_ENDPOINT=http://minio:9000
export CMA_JWT_SECRET=fixture-only-not-used-by-a-running-service
export CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL=bootstrap@example.org
export CMA_BOOTSTRAP_PLATFORM_ADMIN_NAME=fixture
export CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD=fixture-only
for file in docker-compose.yml docker-compose.app.yml; do
  docker compose --env-file .env.example -f "$file" config --format json | python3 -c '
import json, os, sys
env = json.load(sys.stdin)["services"]["console"]["environment"]
for name in ("EMAIL", "NAME", "PASSWORD"):
    key = "CMA_BOOTSTRAP_PLATFORM_ADMIN_" + name
    if env.get(key) != os.environ[key]:
        raise SystemExit("Bootstrap parameter missing: " + key)
'
done
