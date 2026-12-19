# shellcheck shell=bash
# deploy/*.sh 공통 함수. 직접 실행하지 않는다.

DEPLOY_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ENV_FILE=$DEPLOY_DIR/.env
TAGS_FILE=$DEPLOY_DIR/.tags.env
LOCK_FILE=$DEPLOY_DIR/.deploy.lock
DB_CLIENT_IMAGE=mysql:9.7

# 연결이 끊긴 SSH에 출력하다가 작업이 중간에 죽지 않게 출력 실패는 무시한다
say() { echo "$*" 2>/dev/null || true; }
die() { echo "오류: $*" >&2 || true; exit 1; }

# .env를 셸로 실행하지 않고 값만 읽는다. 바깥 따옴표 한 겹은 벗긴다(Docker Compose와 같게).
env_get() {
    local value
    value=$(sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1)
    value=${value%$'\r'}
    case $value in
        \'*\') value=${value#\'}; value=${value%\'} ;;
        \"*\") value=${value#\"}; value=${value%\"} ;;
    esac
    printf '%s' "${value:-${2:-}}"
}

require_env_file() { [[ -f $ENV_FILE ]] || die "$ENV_FILE 이 없습니다. .env.example을 복사해 채우세요."; }

dc() {
    local files=(-f "$DEPLOY_DIR/compose.yaml") size
    size=$(env_get SERVER_SIZE)
    case $size in
        '') ;;
        small) files+=(-f "$DEPLOY_DIR/compose.small.yaml") ;;
        *) die ".env의 SERVER_SIZE는 small이거나 없어야 합니다(지금: $size)." ;;
    esac
    [[ -f $TAGS_FILE ]] || : >"$TAGS_FILE"
    docker compose --project-directory "$DEPLOY_DIR" "${files[@]}" \
        --env-file "$ENV_FILE" --env-file "$TAGS_FILE" "$@"
}

# 배포와 복원이 겹치지 않게 같은 잠금을 쓴다. 기다렸다가 시간 안에 못 잡으면 끝낸다.
take_lock() {
    exec 9>"$LOCK_FILE"
    flock -w "${DEPLOY_LOCK_WAIT:-900}" 9 || die "다른 배포나 복원이 진행 중입니다."
}

# DB_URL(jdbc:mysql://호스트[:포트]/이름[?옵션])에서 DB_HOST, DB_PORT, DB_NAME을 정한다
parse_db_url() {
    local url
    url=$(env_get DB_URL)
    [[ $url =~ ^jdbc:mysql://([A-Za-z0-9.-]+)(:([0-9]+))?/([A-Za-z0-9_]+)(\?.*)?$ ]] \
        || die "DB_URL 형식이 jdbc:mysql://호스트:3306/DB이름?옵션 이 아닙니다."
    DB_HOST=${BASH_REMATCH[1]}
    DB_PORT=${BASH_REMATCH[3]:-3306}
    # shellcheck disable=SC2034 # 이 파일을 읽는 스크립트들이 쓴다
    DB_NAME=${BASH_REMATCH[4]}
}

# 비밀번호는 명령 인자나 환경변수가 아니라 권한 600 파일로만 넘긴다(ps, docker inspect, 로그에 보이지 않는다)
write_client_config() {
    local file=$1 user=$2 password=$3
    password=${password//\\/\\\\}
    password=${password//\"/\\\"}
    (
        umask 077
        printf '[client]\nhost=%s\nport=%s\nuser="%s"\npassword="%s"\nssl-mode=REQUIRED\ndefault-character-set=utf8mb4\n' \
            "$DB_HOST" "$DB_PORT" "$user" "$password" >"$file"
    )
}

# db_client <설정 파일> <mysql|mysqldump> [인자...]. 표준 입출력을 그대로 잇는다.
db_client() {
    local config=$1 program=$2 network=host
    shift 2
    # compose의 mysql 컨테이너는 호스트에 포트를 열지 않으므로 그 네트워크로 들어간다
    [[ $DB_HOST == mysql ]] && network=tripbudgetplanner_db
    # init: 없으면 PID 1인 mysqldump가 종료 신호를 무시해, 백업을 멈춰도 DB 잠금을 쥔 채 남는다
    # log-driver none: 덤프 내용이 컨테이너 로그 파일에 남지 않게 한다
    docker run --rm -i --init --log-driver none --network "$network" \
        -v "$config:/run/client.cnf:ro" "$DB_CLIENT_IMAGE" \
        "$program" --defaults-extra-file=/run/client.cnf "$@"
}

# 백업 저장소: oci(기본, OCI Object Storage) 또는 s3(AWS S3). 인증은 VM에 붙인 권한(instance principal, IAM 역할)만 쓴다.
read_backup_storage() {
    BACKUP_STORAGE=$(env_get BACKUP_STORAGE oci)
    BACKUP_BUCKET=$(env_get BACKUP_BUCKET)
    [[ $BACKUP_STORAGE == oci || $BACKUP_STORAGE == s3 ]] || die ".env의 BACKUP_STORAGE는 oci 또는 s3여야 합니다."
    [[ -n $BACKUP_BUCKET ]] || die ".env에 BACKUP_BUCKET이 필요합니다."
}
oci_object() { oci os object "$@" --auth instance_principal --bucket-name "$BACKUP_BUCKET"; }
aws_cli() { aws --region "$(env_get BACKUP_S3_REGION ap-northeast-2)" "$@"; }

# backup_list <접두어>: "이름<TAB>크기"를 한 줄에 하나씩
backup_list() {
    if [[ $BACKUP_STORAGE == s3 ]]; then
        aws_cli s3api list-objects-v2 --bucket "$BACKUP_BUCKET" --prefix "$1" --output json \
            | jq -r '.Contents[]? | [.Key, .Size] | @tsv'
    else
        oci_object list --prefix "$1" --all --output json | jq -r '.data[]? | [.name, .size] | @tsv'
    fi
}
# backup_put <파일> <이름>
backup_put() {
    if [[ $BACKUP_STORAGE == s3 ]]; then
        aws_cli s3 cp --only-show-errors --content-type application/gzip "$1" "s3://$BACKUP_BUCKET/$2"
    else
        oci_object put --name "$2" --file "$1" --content-type application/gzip --force >/dev/null
    fi
}
# backup_get <이름> <파일>
backup_get() {
    if [[ $BACKUP_STORAGE == s3 ]]; then
        aws_cli s3 cp --only-show-errors "s3://$BACKUP_BUCKET/$1" "$2"
    else
        oci_object get --name "$1" --file "$2" >/dev/null
    fi
}
# backup_delete <이름>
backup_delete() {
    if [[ $BACKUP_STORAGE == s3 ]]; then
        aws_cli s3api delete-object --bucket "$BACKUP_BUCKET" --key "$1" >/dev/null
    else
        oci_object delete --object-name "$1" --force >/dev/null
    fi
}

# DB 관리자 계정. 환경변수가 없으면 물어본다(입력한 비밀번호는 화면에 나오지 않는다).
read_admin_credentials() {
    ADMIN_USER=${DB_ADMIN_USERNAME:-}
    ADMIN_PASSWORD=${DB_ADMIN_PASSWORD:-}
    [[ -n $ADMIN_USER ]] || read -r -p "DB 관리자 사용자명: " ADMIN_USER
    if [[ -z $ADMIN_PASSWORD ]]; then
        read -r -s -p "DB 관리자 비밀번호: " ADMIN_PASSWORD
        echo
    fi
}
