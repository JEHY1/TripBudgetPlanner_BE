#!/usr/bin/env bash
# GHCR에 로그인해 이미지를 올린다. GHCR이 가끔 "unknown blob"처럼 일시적으로 실패하므로 push만 최대 3번 시도한다.
#
#   GHCR_TOKEN=... GITHUB_ACTOR=... .github/scripts/push-image.sh <이미지>
#
# 끝까지 실패하면 실패로 끝나 배포로 넘어가지 않는다. 로그인 실패와 권한 오류는 다시 시도하지 않는다.
set -euo pipefail

image=${1:?올릴 이미지가 필요합니다}
read -r -a waits <<<"${PUSH_RETRY_WAITS:-10 30}" # 시도 사이에 기다리는 초
attempts=$((${#waits[@]} + 1))
output=$(mktemp)

# 어떻게 끝나든 로그아웃한다. 로그아웃 결과가 push의 성공, 실패를 바꾸지 않는다
# shellcheck disable=SC2317 # trap이 부른다
cleanup() {
    rm -f "$output"
    docker logout ghcr.io || echo "::warning::docker logout에 실패했습니다."
}
trap cleanup EXIT

docker login ghcr.io --username "$GITHUB_ACTOR" --password-stdin <<<"$GHCR_TOKEN"

for ((attempt = 1; attempt <= attempts; attempt++)); do
    echo "docker push 시도 $attempt/$attempts"
    if docker push "$image" 2>&1 | tee "$output"; then
        echo "docker push 성공(시도 $attempt/$attempts)"
        exit 0
    fi
    if grep -qiE 'denied|unauthorized|forbidden|authentication required' "$output"; then
        echo "::error::권한 오류라 다시 시도하지 않습니다(시도 $attempt/$attempts)."
        exit 1
    fi
    if ((attempt < attempts)); then
        echo "::warning::docker push 실패(시도 $attempt/$attempts). ${waits[attempt - 1]}초 뒤 다시 시도합니다."
        sleep "${waits[attempt - 1]}"
    fi
done
echo "::error::docker push가 $attempts번 모두 실패했습니다."
exit 1
