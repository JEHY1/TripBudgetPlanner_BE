#!/usr/bin/env bash
# 백업을 지정한 DB에 복원한다. 대상 이름을 직접 입력해야 진행한다.
#
#   deploy/restore-db.sh <latest|객체 이름|로컬 .sql.gz> --database <DB 이름> [--overwrite]
#
# 비어 있지 않은 DB는 --overwrite 없이는 거부하고, 운영 DB는 백엔드가 멈춰 있을 때만 덮어쓴다.
# 평소에는 새 이름(예: restore_check)에 복원해 내용을 먼저 확인한다.
set -euo pipefail
umask 077
# shellcheck source=deploy/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

source_name='' target='' overwrite=no
while (($#)); do
    case $1 in
        --database) target=${2:-}; shift 2 || die "--database 뒤에 DB 이름이 필요합니다." ;;
        --overwrite) overwrite=yes; shift ;;
        -*) die "모르는 옵션: $1" ;;
        *) [[ -z $source_name ]] || die "백업은 하나만 지정합니다."; source_name=$1; shift ;;
    esac
done
[[ -n $source_name && -n $target ]] || die "사용법: restore-db.sh <latest|객체 이름|로컬 .sql.gz> --database <DB 이름> [--overwrite]"
[[ $target =~ ^[A-Za-z0-9_]+$ ]] || die "DB 이름에는 영문, 숫자, 밑줄만 쓸 수 있습니다."
case ${target,,} in mysql | sys | information_schema | performance_schema) die "시스템 DB에는 복원할 수 없습니다." ;; esac
require_env_file
parse_db_url
take_lock

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dump=$work/dump.sql.gz
if [[ -f $source_name ]]; then
    cp -- "$source_name" "$dump"
else
    bucket=$(env_get BACKUP_BUCKET)
    [[ -n $bucket ]] || die ".env에 BACKUP_BUCKET이 필요합니다."
    if [[ $source_name == latest ]]; then
        source_name=$(oci os object list --auth instance_principal --bucket-name "$bucket" --prefix "db/$DB_NAME-" --all --output json \
            | jq -r '[.data[]?.name] | sort | last // empty')
        [[ -n $source_name ]] || die "버킷에 $DB_NAME 백업이 없습니다."
    fi
    oci os object get --auth instance_principal --bucket-name "$bucket" --name "$source_name" --file "$dump" >/dev/null
fi
# 대상을 건드리기 전에 백업이 온전한지 확인한다
gzip -t "$dump" || die "백업 파일이 손상되었습니다."
[[ $(gzip -dc "$dump" | tail -n 1) == "-- Dump completed"* ]] || die "끝까지 쓰이지 않은 백업입니다."

read_admin_credentials
write_client_config "$work/client.cnf" "$ADMIN_USER" "$ADMIN_PASSWORD"
tables=$(db_client "$work/client.cnf" mysql --batch --skip-column-names </dev/null \
    --execute "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '$target'")
[[ $tables =~ ^[0-9]+$ ]] || die "대상 DB의 상태를 확인하지 못했습니다."

if ((tables > 0)) && [[ $overwrite != yes ]]; then
    die "$DB_HOST/$target 에 테이블이 $tables 개 있습니다. 정말 지우고 복원하려면 --overwrite를 붙이세요."
fi
is_live=no
if [[ ${target,,} == "${DB_NAME,,}" ]]; then
    is_live=yes
    [[ -z $(dc ps -q --status running backend) ]] || die "운영 DB입니다. 먼저 백엔드를 멈추세요: deploy/dc.sh stop backend"
fi

echo "백업:   $source_name"
echo "대상:   $DB_HOST/$target (지금 테이블 $tables 개$([[ $is_live == yes ]] && echo ', 운영 DB'))"
((tables == 0)) || echo "주의:   대상 DB의 모든 테이블과 데이터를 지운 뒤 복원합니다."
read -r -p "계속하려면 $DB_HOST/$target 을(를) 그대로 입력하세요: " answer || true
[[ ${answer:-} == "$DB_HOST/$target" ]] || die "입력이 달라 멈췄습니다. 아무것도 바꾸지 않았습니다."

{
    ((tables == 0)) || echo "DROP DATABASE \`$target\`;"
    echo "CREATE DATABASE IF NOT EXISTS \`$target\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
} | db_client "$work/client.cnf" mysql
gzip -dc "$dump" | db_client "$work/client.cnf" mysql "$target" \
    || die "복원이 중간에 실패했습니다. $DB_HOST/$target 은 불완전합니다. 원인을 고친 뒤 --overwrite로 다시 실행하세요."
say "복원 완료: $DB_HOST/$target"
[[ $is_live == no ]] || say "백엔드를 다시 켜세요: deploy/dc.sh start backend"
