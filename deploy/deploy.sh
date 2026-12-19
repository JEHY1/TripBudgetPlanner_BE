#!/usr/bin/env bash
# VM에서 이미지 하나를 바꿔 띄우고 헬스체크한다. 실패하면 이전 이미지로 되돌리고 실패로 끝난다.
#
#   deploy/deploy.sh be|fe <커밋 SHA 40자>
#
# GitHub Actions는 SSH로만 부른다. authorized_keys의 강제 명령이 다음처럼 실행하고,
# 접속한 쪽이 보낸 문자열(예: "be <SHA>")은 명령으로 실행하지 않고 인자로만 해석한다.
#   command="/opt/tripbudgetplanner/deploy/deploy.sh --ssh be",restrict ssh-ed25519 AAAA...
#
# backend는 새 이미지로 바꾸기 직전에 DB를 백업하고, 백업에 실패하면 아무것도 바꾸지 않고 멈춘다.
# Flyway migration은 되돌리지 않는다. 한계는 docs/배포_안내서.md "되돌리기" 참고.
set -euo pipefail
umask 077
# shellcheck source=deploy/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

allowed="be fe"
warning="경고: "
if [[ ${1:-} == --ssh ]]; then
    allowed=${2:?--ssh 뒤에 be 또는 fe가 필요합니다}
    warning="::warning::" # Actions가 실행 요약에 경고로 띄운다
    read -r -a words <<<"${SSH_ORIGINAL_COMMAND:-}" || true
    # "deploy/deploy.sh fe <SHA>"처럼 스크립트 이름을 붙여 보내도 받는다
    [[ ${words[0]:-} == deploy/deploy.sh || ${words[0]:-} == deploy.sh ]] && words=("${words[@]:1}")
    set -- "${words[@]}"
fi

[[ $# -eq 2 ]] || die "사용법: deploy.sh be|fe <커밋 SHA 40자>"
component=$1
tag=$2
[[ $tag =~ ^[0-9a-f]{40}$ ]] || die "태그는 커밋 SHA 40자(소문자 16진수)여야 합니다."
case $component in
    be) service=backend key=BE ;;
    fe) service=web key=FE ;;
    *) die "첫 인자는 be 또는 fe여야 합니다." ;;
esac
[[ " $allowed " == *" $component "* ]] || die "이 SSH 키로는 $allowed 만 배포할 수 있습니다."

require_env_file
trap '' HUP PIPE
take_lock

repository=ghcr.io/jehy1/tripbudgetplanner-$component
log=$DEPLOY_DIR/.deploy.log
domain=$(env_get APP_DOMAIN)
[[ -f $TAGS_FILE ]] || : >"$TAGS_FILE"

tag_get() { sed -n "s/^$1=//p" "$TAGS_FILE" | tail -n 1; }
tag_set() {
    local temporary
    temporary=$(mktemp "$TAGS_FILE.XXXXXX")
    { grep -v "^$1=" "$TAGS_FILE" || true; [[ -z $2 ]] || echo "$1=$2"; } >"$temporary"
    mv "$temporary" "$TAGS_FILE"
}

start() {
    tag_set "${key}_TAG" "$1"
    # 출력은 공개 저장소의 Actions 로그로 나가지 않게 VM의 파일에만 남긴다
    dc up -d --no-deps --force-recreate "$service" >>"$log" 2>&1
}

running() { [[ -n $(dc ps -q --status running "$1" 2>/dev/null) ]]; }

# backend: 컨테이너 헬스체크(DB 포함)가 healthy가 될 때까지. 계속 죽었다 살아나면 일찍 포기한다.
backend_healthy() {
    local deadline=$((SECONDS + ${DEPLOY_HEALTH_TIMEOUT:-300})) id state='' restarts=0 health=''
    while ((SECONDS < deadline)); do
        id=$(dc ps -a -q "$service" 2>/dev/null) || id=
        if [[ -n $id ]]; then
            read -r state restarts health < <(docker inspect \
                -f '{{.State.Status}} {{.RestartCount}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$id") || true
            [[ $state == running && $health == healthy ]] && return 0
            [[ $health == unhealthy ]] && return 1
            ((restarts >= 3)) && return 1
        fi
        sleep 3
    done
    return 1
}

# Caddy를 거친 실제 HTTPS 응답. 인증서가 아직 없는 문제(DNS 미연결 등)는 이미지 탓이 아니므로 경고만 한다.
https_ok() {
    local path=$1 code=000 status=0 attempt
    for ((attempt = 0; attempt < 12; attempt++)); do
        status=0
        code=$(curl --silent --output /dev/null --write-out '%{http_code}' --max-time 10 \
            --resolve "$domain:443:127.0.0.1" "https://$domain$path") || status=$?
        [[ $status -eq 0 && $code == 200 ]] && return 0
        sleep 5
    done
    if [[ $status -eq 35 || $status -eq 60 ]]; then
        say "경고: HTTPS 인증서가 아직 없어 주소 확인을 건너뜁니다. 도메인 연결과 80/443 포트를 확인하세요."
        return 0
    fi
    say "HTTPS 확인 실패: $path (HTTP $code, curl $status)"
    return 1
}

healthy() {
    if [[ $component == be ]]; then
        backend_healthy || return 1
        # 첫 배포처럼 Caddy가 아직 없으면 컨테이너 확인까지만 한다
        if running web; then https_ok /api/v1/regions; fi
    else
        dc exec -T web test -s /srv/index.html >>"$log" 2>&1 || return 1
        https_ok /
    fi
}

# 새 backend는 뜨면서 migration을 적용하고, 이미지를 되돌려도 DB는 되돌아가지 않는다. 그래서 바꾸기 직전의 DB를 남긴다.
# 백업 출력에는 버킷과 DB 이름이 있으므로 VM의 파일에만 남기고 여기서는 결과만 알린다.
backup_before_migration() {
    local container status=0
    container=$(dc ps -q --status running "$service" 2>/dev/null) || container=
    if [[ -n $container && $(docker inspect -f '{{.Config.Image}}' "$container" 2>/dev/null) == "$repository:$tag" ]]; then
        say "이미 실행 중인 버전이라 DB를 백업하지 않습니다."
        return 0
    fi
    if [[ -z $(env_get BACKUP_BUCKET) ]]; then
        say "${warning}DB를 백업하지 않고 배포합니다. VM의 deploy/.env에 BACKUP_BUCKET이 없습니다. docs/배포_안내서.md 10장을 보고 백업을 켜세요."
        return 0
    fi
    say "DB를 백업합니다"
    # timeout이 백업을 다른 프로세스 그룹에서 돌려 Ctrl+C가 백업에 닿지 않는다. 백업이 끝난 뒤 배포로 넘어가지 않고 멈춘다
    trap 'die "중단했습니다. 실행 중인 서비스는 바꾸지 않았습니다."' INT
    # 9>&-: 이 스크립트가 죽어도 남은 백업이 배포 잠금을 쥐고 있지 않게 한다. 백업끼리는 .backup.lock이 막는다
    BACKUP_LOCK_WAIT=${DEPLOY_BACKUP_LOCK_WAIT:-300} timeout --kill-after=30 "${DEPLOY_BACKUP_TIMEOUT:-900}" \
        "$DEPLOY_DIR/backup-db.sh" --skip-empty </dev/null >>"$log" 2>&1 9>&- || status=$?
    trap - INT
    case $status in
        0) say "DB 백업 완료" ;;
        100) say "DB가 비어 있어 백업하지 않았습니다(첫 배포)." ;;
        *)
            echo "배포 전 백업 실패: 종료 코드 $status (124는 시간 초과)" >>"$log"
            die "DB 백업에 실패해 배포를 멈췄습니다. 실행 중인 서비스는 바꾸지 않았습니다. 원인은 VM의 $log 에 있습니다."
            ;;
    esac
}

previous=$(tag_get "${key}_TAG")
date -u +"=== %FT%TZ $component $tag (이전: ${previous:-없음})" >"$log"

say "이미지를 준비합니다: $repository:$tag"
# 태그가 커밋 SHA라 내용이 바뀌지 않는다. 이미 있으면 다시 받지 않는다(되돌리기가 빠르다).
docker image inspect "$repository:$tag" >/dev/null 2>&1 || docker pull --quiet "$repository:$tag" >>"$log" 2>&1 \
    || die "이미지를 받지 못했습니다. 태그와 GHCR 패키지 공개 여부를 확인하세요. 실행 중인 서비스는 바꾸지 않았습니다."

[[ $component != be ]] || backup_before_migration

say "교체하고 헬스체크합니다: $service"
if start "$tag" && healthy; then
    [[ $previous == "$tag" || -z $previous ]] || tag_set "${key}_PREVIOUS_TAG" "$previous"
    kept=$(tag_get "${key}_PREVIOUS_TAG")
    # 디스크가 차지 않게 지금 것과 바로 이전 것만 남긴다
    docker image ls --format '{{.Repository}}:{{.Tag}}' "$repository" | while read -r image; do
        [[ $image == "$repository:$tag" || $image == "$repository:$kept" ]] || docker image rm "$image" >>"$log" 2>&1 || true
    done
    say "배포 완료: $component $tag"
    exit 0
fi

dc logs --no-color --tail 200 "$service" >>"$log" 2>&1 || true
if [[ -z $previous || $previous == "$tag" ]]; then
    die "헬스체크에 실패했고 되돌릴 이전 이미지가 없습니다. VM의 $log 를 확인하세요."
fi
say "헬스체크에 실패해 이전 이미지로 되돌립니다: $previous"
if start "$previous" && healthy; then
    die "배포 실패. 이전 이미지($previous)로 되돌렸습니다. 원인은 VM의 $log 에 있습니다. DB migration은 되돌아가지 않습니다."
fi
die "배포와 되돌리기가 모두 실패했습니다. 바로 확인하세요: VM의 $log, docs/배포_안내서.md \"되돌리기\"."
