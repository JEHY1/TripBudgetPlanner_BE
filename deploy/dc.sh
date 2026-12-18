#!/usr/bin/env bash
# 운영 설정(.env)과 현재 이미지 태그(.tags.env)를 함께 읽어 docker compose를 실행한다. 예: deploy/dc.sh logs -f backend
set -euo pipefail
# shellcheck source=deploy/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
require_env_file
dc "$@"
