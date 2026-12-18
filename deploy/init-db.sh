#!/usr/bin/env bash
# 빈 DB와 앱 계정, 백업 계정을 만든다(여러 번 실행해도 된다). 이름과 비밀번호는 .env에서 읽는다.
# 이미 있는 계정은 .env의 비밀번호로 맞춘다. 테이블은 서버가 뜰 때 Flyway가 만든다.
set -euo pipefail
# shellcheck source=deploy/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
require_env_file
parse_db_url

sql_string() {
    local value=${1//\\/\\\\}
    printf "'%s'" "${value//\'/\\\'}"
}
app_user=$(env_get DB_USERNAME) app_password=$(env_get DB_PASSWORD)
backup_user=$(env_get BACKUP_DB_USERNAME) backup_password=$(env_get BACKUP_DB_PASSWORD)
for value in "$app_user" "$app_password" "$backup_user" "$backup_password"; do
    [[ -n $value ]] || die ".env에 DB_USERNAME, DB_PASSWORD, BACKUP_DB_USERNAME, BACKUP_DB_PASSWORD가 모두 필요합니다."
done
read_admin_credentials
[[ $ADMIN_USER != "$app_user" && $ADMIN_USER != "$backup_user" ]] || die "앱과 백업에는 관리자 계정을 쓰지 마세요."

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
write_client_config "$work/client.cnf" "$ADMIN_USER" "$ADMIN_PASSWORD"

db_client "$work/client.cnf" mysql <<SQL
CREATE DATABASE IF NOT EXISTS \`$DB_NAME\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS $(sql_string "$app_user")@'%' IDENTIFIED BY $(sql_string "$app_password") REQUIRE SSL;
ALTER USER $(sql_string "$app_user")@'%' IDENTIFIED BY $(sql_string "$app_password") REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES ON \`$DB_NAME\`.* TO $(sql_string "$app_user")@'%';
CREATE USER IF NOT EXISTS $(sql_string "$backup_user")@'%' IDENTIFIED BY $(sql_string "$backup_password") REQUIRE SSL;
ALTER USER $(sql_string "$backup_user")@'%' IDENTIFIED BY $(sql_string "$backup_password") REQUIRE SSL;
GRANT SELECT, SHOW VIEW, TRIGGER ON \`$DB_NAME\`.* TO $(sql_string "$backup_user")@'%';
SQL
say "준비 완료: $DB_HOST/$DB_NAME, 앱 계정 $app_user, 백업 계정 $backup_user"
