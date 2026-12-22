#!/usr/bin/env bash
# push-image.sh를 가짜 docker로 시험한다. 아무것도 올리지 않는다.
set -euo pipefail

script=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/push-image.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin"
# 부른 명령을 적고, push는 FAKE_FAILS번까지 FAKE_ERROR를 내며 실패한다
cat >"$work/bin/docker" <<'FAKE'
#!/usr/bin/env bash
echo "$1" >>"$FAKE_CALLS"
case $1 in
    login)
        [[ $(cat) == "$GHCR_TOKEN" ]] || exit 9
        [[ -z ${FAKE_LOGIN_FAILS:-} ]] || { echo "denied: denied" >&2; exit 1; }
        ;;
    push)
        [[ $(grep -c '^push$' "$FAKE_CALLS") -gt $FAKE_FAILS ]] || { echo "$FAKE_ERROR" >&2; exit 1; }
        ;;
    logout) [[ -z ${FAKE_LOGOUT_FAILS:-} ]] || exit 1 ;;
esac
FAKE
chmod +x "$work/bin/docker"

# check <이름> <기대 종료 코드> <기대 명령 순서> <로그에 있어야 할 글> [환경변수...]
check() {
    local name=$1 want=$2 calls=$3 text=$4 status=0
    shift 4
    : >"$work/calls"
    env PATH="$work/bin:$PATH" FAKE_CALLS="$work/calls" FAKE_FAILS=0 FAKE_ERROR="unknown blob" \
        GHCR_TOKEN=fake-token-value GITHUB_ACTOR=tester PUSH_RETRY_WAITS="0 0" "$@" \
        bash "$script" example/image:test >"$work/log" 2>&1 || status=$?
    if [[ $status != "$want" || $(xargs <"$work/calls") != "$calls" ]] \
        || ! grep -qF "$text" "$work/log" || grep -qF fake-token-value "$work/log"; then
        echo "실패: $name (종료 코드 $status, 명령: $(xargs <"$work/calls"))" >&2
        cat "$work/log" >&2
        exit 1
    fi
    echo "ok: $name"
}

check "처음에 성공" 0 "login push logout" "성공(시도 1/3)"
check "첫 시도 실패 뒤 성공" 0 "login push push logout" "성공(시도 2/3)" FAKE_FAILS=1
check "세 번 모두 실패" 1 "login push push push logout" "3번 모두 실패" FAKE_FAILS=3
check "권한 오류는 한 번만" 1 "login push logout" "denied: permission_denied" FAKE_FAILS=3 FAKE_ERROR="denied: permission_denied: write_package"
check "로그인 실패는 push하지 않음" 1 "login logout" "denied: denied" FAKE_LOGIN_FAILS=1
check "로그아웃 실패가 push 성공을 바꾸지 않음" 0 "login push logout" "logout에 실패" FAKE_LOGOUT_FAILS=1
check "로그아웃 실패가 push 실패를 숨기지 않음" 1 "login push push push logout" "3번 모두 실패" FAKE_FAILS=3 FAKE_LOGOUT_FAILS=1
