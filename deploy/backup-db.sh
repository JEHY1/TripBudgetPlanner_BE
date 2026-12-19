#!/usr/bin/env bash
# 운영 DB를 일관된 스냅샷으로 덤프해 Object Storage(OCI 또는 AWS S3)에 올리고 보관 기간이 지난 백업을 지운다.
# systemd timer(deploy/systemd/tbp-db-backup.timer)가 매일 실행한다. 인증은 VM에 붙인 권한(instance principal, IAM 역할)이라 키 파일이 없다.
# deploy.sh도 새 backend로 바꾸기 직전에 부른다. 그때만 아래 둘을 쓴다.
#   --skip-empty          테이블이 하나도 없으면 백업하지 않고 종료 코드 100으로 끝난다(빈 백업이 latest가 되지 않게)
#   BACKUP_LOCK_WAIT=초   다른 백업이 끝나기를 기다리는 시간. 없으면 기다리지 않는다
set -euo pipefail
umask 077
# shellcheck source=deploy/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
require_env_file
parse_db_url

read_backup_storage
user=$(env_get BACKUP_DB_USERNAME)
password=$(env_get BACKUP_DB_PASSWORD)
retention_days=$(env_get BACKUP_RETENTION_DAYS 14)
max_total_gb=$(env_get BACKUP_MAX_TOTAL_GB 15)
keep_at_least=3
prefix=db/
[[ -n $user && -n $password ]] || die ".env에 BACKUP_DB_USERNAME, BACKUP_DB_PASSWORD가 필요합니다."
[[ $retention_days =~ ^[1-9][0-9]*$ && $max_total_gb =~ ^[1-9][0-9]*$ ]] || die "보관 기간과 최대 용량은 1 이상의 정수여야 합니다."

# "이름<TAB>크기"를 오래된 것부터. 이 스크립트가 만든 이름만 다룬다
list_backups() {
    backup_list "$prefix" | { grep -P '^db/[A-Za-z0-9_]+-[0-9]{8}T[0-9]{6}Z\.sql\.gz\t' || true; } | sort -t- -k2
}

exec 8>"$DEPLOY_DIR/.backup.lock"
flock -w "${BACKUP_LOCK_WAIT:-0}" 8 || die "다른 백업이 진행 중입니다."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
write_client_config "$work/client.cnf" "$user" "$password"

if [[ ${1:-} == --skip-empty ]]; then
    tables=$(db_client "$work/client.cnf" mysql --batch --skip-column-names "$DB_NAME" \
        --execute "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()" </dev/null)
    [[ $tables =~ ^[0-9]+$ ]] || die "DB의 상태를 확인하지 못했습니다."
    if ((tables == 0)); then
        say "테이블이 없는 DB라 백업하지 않습니다: $DB_NAME"
        exit 100
    fi
fi

name=$prefix$DB_NAME-$(date -u +%Y%m%dT%H%M%SZ).sql.gz
dump=$work/dump.sql.gz
# single-transaction: InnoDB 스냅샷 하나로 읽어 서비스 중에도 일관된다. 도중에 테이블 구조가 바뀌면(배포 migration) 실패할 수 있다
db_client "$work/client.cnf" mysqldump --single-transaction --quick --skip-lock-tables --triggers --hex-blob \
    --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 "$DB_NAME" | gzip -9 >"$dump"
[[ $(gzip -dc "$dump" | tail -n 1) == "-- Dump completed"* ]] || die "덤프가 끝까지 쓰이지 않았습니다."
size=$(stat -c %s "$dump")

backup_put "$dump" "$name"
backups=$(list_backups)
uploaded=$(awk -F '\t' -v name="$name" '$1 == name { print $2 }' <<<"$backups")
[[ $uploaded == "$size" ]] || die "올린 백업의 크기가 다릅니다(로컬 $size, 저장소 ${uploaded:-없음}). 이전 백업은 지우지 않았습니다."
say "백업 완료: $name ($size 바이트)"

# 새 백업을 확인한 뒤에만 지운다. 최근 몇 개는 기간이나 용량과 관계없이 남긴다
cutoff=$(date -u -d "-$retention_days days" +%Y%m%dT%H%M%SZ)
count=$(wc -l <<<"$backups")
total=$(awk -F '\t' '{ sum += $2 } END { printf "%.0f", sum }' <<<"$backups")
limit=$((max_total_gb * 1000 * 1000 * 1000))
while IFS=$'\t' read -r old old_size; do
    ((count > keep_at_least)) || break
    stamp=${old##*-}
    stamp=${stamp%.sql.gz}
    if [[ $stamp < $cutoff ]] || ((total > limit)); then
        backup_delete "$old"
        say "오래된 백업 삭제: $old"
        count=$((count - 1))
        total=$((total - old_size))
    else
        break
    fi
done <<<"$backups"
((total <= limit)) || die "백업 합계가 ${max_total_gb}GB를 넘습니다($total 바이트). 저장소 한도와 요금을 확인하세요."
say "보관 중: $count 개, $total 바이트"
