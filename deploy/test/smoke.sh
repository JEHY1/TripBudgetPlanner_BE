#!/usr/bin/env bash
# 배포 구성을 실제 컨테이너로 끝까지 확인한다(CI 전용, linux/arm64). 임시 MySQL, 임시 정적 파일, 가짜 Object Storage를 쓴다.
# deploy/.env와 운영과 같은 이름의 볼륨을 만들므로 운영 VM이나 개발 PC에서 실행하지 않는다.
# shellcheck disable=SC2016 # 비밀번호의 $는 글자 그대로다
set -Eeuo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
[[ ${CI:-} == true && ! -e deploy/.env ]] || { echo "CI에서만 실행합니다." >&2; exit 1; }

work=$(mktemp -d)
export FAKE_OCI_DIR=$work/bucket DB_ADMIN_USERNAME=root DB_ADMIN_PASSWORD='Root#1 "pa$s'
mkdir -p "$work/bin" "$FAKE_OCI_DIR/db"
install -m 0755 deploy/test/fake-oci.sh "$work/bin/oci"
PATH=$work/bin:$PATH

section() { printf '\n== %s\n' "$*"; }
ok() { echo "  ok: $*"; }
fail() {
    trap - ERR
    echo "  실패: $*" >&2
    cat "$work/refused" deploy/.deploy.log >&2 2>/dev/null || true
    deploy/dc.sh --profile mysql ps -a >&2 || true
    deploy/dc.sh logs --tail 80 >&2 || true
    exit 1
}
trap 'fail "smoke.sh $LINENO 행"' ERR
expect() { [[ $2 == "$3" ]] || fail "$1: 기대 '$3', 실제 '$2'"; ok "$1 = $3"; }
refuses() {
    local label=$1
    shift
    if "$@" >"$work/refused" 2>&1; then fail "$label: 거부하지 않음"; fi
    ok "거부: $label ($(tail -n 1 "$work/refused"))"
}

good=$(printf 'a%.0s' {1..40}) next=$(printf 'b%.0s' {1..40}) broken=$(printf 'c%.0s' {1..40})
be=ghcr.io/jehy1/tripbudgetplanner-be fe=ghcr.io/jehy1/tripbudgetplanner-fe
base=https://localhost

section "이미지"
docker build --quiet -t "$be:$good" . >/dev/null
docker tag "$be:$good" smoke-be:next
printf 'FROM busybox\nCMD ["false"]\n' | docker build --quiet -t smoke-be:broken - >/dev/null
mkdir -p "$work/fe/assets"
echo '<!doctype html><title>smoke</title>' >"$work/fe/index.html"
echo 'self.x = 1' >"$work/fe/sw.js"
echo 'console.log(1)' >"$work/fe/assets/index-abc123.js"
printf 'FROM caddy:2-alpine\nCOPY . /srv\n' >"$work/fe.Dockerfile"
docker build --quiet -t "$fe:$good" -f "$work/fe.Dockerfile" "$work/fe" >/dev/null
docker tag "$fe:$good" smoke-fe:next
printf 'FROM caddy:2-alpine\n' | docker build --quiet -t smoke-fe:broken - >/dev/null
expect "백엔드 이미지 구조" "$(docker image inspect -f '{{.Os}}/{{.Architecture}}' "$be:$good")" linux/arm64
docker run --rm --entrypoint sh "$be:$good" -c 'find / -name ".env*" -not -path "/proc/*" 2>/dev/null | grep .' && fail "이미지에 .env가 있음"
ok "이미지에 .env 없음"

section "환경 파일"
# .env의 작은따옴표 안에 쓸 수 있는 까다로운 문자를 일부러 넣는다
app_password='App#1$x"\y'
backup_password='Backup#1$z"\w'
sed -e 's|^APP_DOMAIN=.*|APP_DOMAIN=localhost|' \
    -e 's|^DB_URL=.*|DB_URL=jdbc:mysql://mysql:3306/tripbudgetplanner?serverTimezone=UTC\&sslMode=REQUIRED|' \
    -e "s|^JWT_SECRET=.*|JWT_SECRET=$(openssl rand -hex 32)|" \
    -e "s|^IDEMPOTENCY_MASTER_KEY=.*|IDEMPOTENCY_MASTER_KEY=$(openssl rand -hex 32)|" \
    -e "s|^PUSH_SUBSCRIPTION_ENC_KEY=.*|PUSH_SUBSCRIPTION_ENC_KEY=$(openssl rand -hex 32)|" \
    -e 's|^BACKUP_BUCKET=.*|BACKUP_BUCKET=smoke-bucket|' \
    -e 's|^# AUTH_LOGIN_IP_MAX_ATTEMPTS=.*|AUTH_LOGIN_IP_MAX_ATTEMPTS=8|' \
    -e 's|^# JWT_ACCESS_EXPIRY_MINUTES=.*|JWT_ACCESS_EXPIRY_MINUTES=60|' \
    -e '/^DB_PASSWORD=/d' -e '/^BACKUP_DB_PASSWORD=/d' deploy/.env.example >deploy/.env
{
    printf "DB_PASSWORD='%s'\n" "$app_password"
    printf "BACKUP_DB_PASSWORD='%s'\n" "$backup_password"
    printf "MYSQL_ROOT_PASSWORD='%s'\n" "$DB_ADMIN_PASSWORD"
} >>deploy/.env
chmod 600 deploy/.env
deploy/dc.sh config --quiet
expect "기본으로 켜지는 서비스" "$(deploy/dc.sh config --services | sort | xargs)" "backend web"

section "대체 DB와 계정"
deploy/dc.sh --profile mysql up -d --wait mysql
deploy/init-db.sh
deploy/init-db.sh >/dev/null
ok "init-db.sh를 다시 실행해도 성공"

section "첫 배포"
deploy/deploy.sh be "$good"
deploy/deploy.sh fe "$good"
# Caddy 내부 인증기관(localhost용)을 믿게 해 이후 확인은 인증서 검증까지 한다
docker cp tripbudgetplanner-web-1:/data/caddy/pki/authorities/local/root.crt "$work/ca.crt"
export CURL_CA_BUNDLE=$work/ca.crt

sql() {
    docker run --rm --network tripbudgetplanner_db -e MYSQL_PWD="$DB_ADMIN_PASSWORD" mysql:9.7 \
        mysql -h mysql -u root --batch --skip-column-names "$@"
}
migrations=$(find src/main/resources/db/migration -name 'V*.sql' | wc -l)
expect "성공한 Flyway migration" "$(sql tripbudgetplanner -e 'SELECT COUNT(*) FROM flyway_schema_history WHERE success')" "$migrations"
expect "Flyway 밖에서 만든 AI 테이블" "$(sql tripbudgetplanner -e "SHOW TABLES LIKE 'SPRING_AI%'" | wc -l)" 0

section "격리"
expect "백엔드 공개 포트" "$(docker port tripbudgetplanner-backend-1 | wc -l)" 0
expect "MySQL 공개 포트" "$(docker port tripbudgetplanner-mysql-1 | wc -l)" 0
expect "Caddy 공개 포트" "$(docker port tripbudgetplanner-web-1 | sort | xargs)" "443/tcp -> 0.0.0.0:443 80/tcp -> 0.0.0.0:80"
expect "백엔드 실행 사용자" "$(docker exec tripbudgetplanner-backend-1 id -u)" 10001
docker exec tripbudgetplanner-backend-1 java -XX:+PrintFlagsFinal -version 2>/dev/null | grep -E ' (MaxHeapSize|UseG1GC) '
docker exec tripbudgetplanner-backend-1 env | grep -E 'BACKUP_|MYSQL_ROOT' && fail "백엔드에 필요 없는 비밀값이 들어감"
expect "내부 헬스 응답" "$(docker exec tripbudgetplanner-backend-1 curl -s http://127.0.0.1:8080/actuator/health | jq -c 'del(.groups)')" '{"status":"UP"}'

code() { curl -s -o "$work/body" -w '%{http_code}' "$@"; }
header_of() { curl -s -o /dev/null -D - "$2" | tr -d '\r' | sed -n "s/^$1: //Ip"; }

section "정적 파일과 헤더"
expect "SPA 새로고침" "$(code "$base/trips/1/report")" 200
grep -q smoke "$work/body"
expect "index.html 캐시" "$(header_of cache-control "$base/trips/1/report")" no-cache
expect "서비스 워커 캐시" "$(header_of cache-control "$base/sw.js")" no-cache
expect "해시 asset 캐시" "$(header_of cache-control "$base/assets/index-abc123.js")" "public, max-age=31536000, immutable"
expect "없는 asset" "$(code "$base/assets/old-000000.js")" 404
expect "없는 asset 캐시 헤더 개수" "$(header_of cache-control "$base/assets/old-000000.js" | wc -l)" 0
for path in /actuator/health /actuator/env /v3/api-docs /swagger-ui/index.html /api/v2/x; do
    expect "외부에서 $path" "$(code "$base$path")" 404
done
for path in / /api/v1/regions; do
    for name in strict-transport-security x-content-type-options x-frame-options content-security-policy referrer-policy; do
        expect "$path $name 개수" "$(header_of "$name" "$base$path" | wc -l)" 1
    done
    expect "$path server 헤더 개수" "$(header_of server "$base$path" | wc -l)" 0
done
expect "HTTP 접속" "$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' http://localhost/trips)" "308 https://localhost/trips"
expect "공개 API" "$(code "$base/api/v1/regions")" 200

section "로그인과 쿠키"
json=(-H 'Content-Type: application/json')
login() { # 아이디 비밀번호 [curl 인자...]
    local id=$1 password=$2
    shift 2
    code "${json[@]}" -d "{\"loginId\":\"$id\",\"password\":\"$password\"}" "$@" "$base/api/v1/auth/login"
}
uuid() { cat /proc/sys/kernel/random/uuid; }
expect "가입" "$(code "${json[@]}" -d '{"loginId":"smoke","password":"smoke-password","nickname":"smoke"}' "$base/api/v1/auth/register")" 201
expect "로그인" "$(login smoke smoke-password -D "$work/headers" -c "$work/jar")" 200
token=$(jq -r .accessToken "$work/body")
cookie=$(tr -d '\r' <"$work/headers" | sed -n 's/^set-cookie: //Ip')
for attribute in Secure HttpOnly SameSite=Strict; do
    [[ $cookie == *"$attribute"* ]] || fail "쿠키에 $attribute 없음"
    ok "쿠키 $attribute"
done
refresh=(-X POST -b "$work/jar" -H 'X-Refresh-Request: 1' "$base/api/v1/auth/refresh")
expect "다른 출처의 refresh" "$(code -H 'Origin: https://evil.example' "${refresh[@]}")" 403
expect "같은 출처의 refresh" "$(code -H "Origin: $base" -c "$work/jar" "${refresh[@]}")" 200
auth=(-H "Authorization: Bearer $token")
expect "인증 API" "$(code "${auth[@]}" "$base/api/v1/users/me")" 200

section "업로드"
today=$(TZ=Asia/Seoul date +%F)
expect "여행 생성" "$(code "${auth[@]}" "${json[@]}" -H "Idempotency-Key: $(uuid)" \
    -d "{\"name\":\"smoke\",\"startDate\":\"$today\",\"endDate\":\"$today\"}" "$base/api/v1/trips")" 201
trip=$(jq -r .id "$work/body")
code -D "$work/headers" -H 'Accept-Encoding: gzip, zstd' "${auth[@]}" "$base/api/v1/trips/$trip" >/dev/null
expect "압축을 받는 브라우저의 ETag" "$(tr -d '\r' <"$work/headers" | sed -n 's/^etag: //Ip')" "\"$(jq -r .version "$work/body")\""
expect "API 응답의 Cache-Control" "$(tr -d '\r' <"$work/headers" | sed -n 's/^cache-control: //Ip')" \
    "$(docker exec tripbudgetplanner-backend-1 curl -s -o /dev/null -D - "${auth[@]}" "http://127.0.0.1:8080/api/v1/trips/$trip" | tr -d '\r' | sed -n 's/^cache-control: //Ip')"
python3 - "$work" <<'PY'
import struct, sys, zlib
def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 8, 8, 8, 2, 0, 0, 0)) \
    + chunk(b"IDAT", zlib.compress(b"".join(b"\0" + b"\xff" * 24 for _ in range(8)))) + chunk(b"IEND", b"")
for name, size in (("ok", 10 * 1024 * 1024), ("big", 11 * 1024 * 1024), ("huge", 14 * 1024 * 1024)):
    open(f"{sys.argv[1]}/{name}.png", "wb").write(png.ljust(size, b"\0"))
PY
upload() {
    code "${auth[@]}" -H "Idempotency-Key: $(uuid)" \
        -F "file=@$work/$1.png;type=image/png" "$base/api/v1/trips/$trip/receipts"
}
status=$(upload ok)
[[ $status == 20[12] ]] || fail "10MB 업로드: $status $(cat "$work/body")"
ok "10MB 업로드 = $status"
receipt=$(jq -r .id "$work/body")
expect "11MB 업로드" "$(upload big)" 413
expect "11MB 업로드 응답 형식" "$(jq -r .status "$work/body")" 413
status=$(upload huge || true)
expect "14MB 업로드" "$status" 413

section "X-Forwarded-For 위조"
# IP 한도를 8로 낮췄다. 아이디와 위조 헤더를 매번 바꿔도 실제 접속 주소 하나로 세어 막혀야 한다
for i in {1..8}; do
    expect "틀린 로그인 $i" "$(login "ghost$i" wrong-password -H "X-Forwarded-For: 203.0.113.$i")" 401
done
expect "위조 헤더를 바꾼 9번째" "$(login ghost9 wrong-password -H 'X-Forwarded-For: 198.51.100.9')" 429
# 다른 실제 주소는 막히지 않아야 한다(모두가 프록시 주소로 합쳐지지 않는다)
other_client() {
    docker run --rm --network tripbudgetplanner_edge --ip 172.30.250.12 curlimages/curl:latest \
        -s -k -o /dev/null -w '%{http_code}' "${json[@]}" -d '{"loginId":"smoke","password":"smoke-password"}' "$@"
}
expect "다른 주소의 로그인" "$(other_client --resolve localhost:443:172.30.250.10 "$base/api/v1/auth/login")" 200
# Caddy를 건너뛰어 백엔드에 직접 보내도 막힌 주소(172.30.250.1)를 사칭할 수 없다
expect "백엔드 직접 접속과 위조 헤더" "$(other_client -H 'X-Forwarded-For: 172.30.250.1' http://172.30.250.20:8080/api/v1/auth/login)" 200

section "배포 스크립트"
refuses "태그가 SHA가 아님" deploy/deploy.sh be latest
refuses "없는 이미지" deploy/deploy.sh be "$(printf 'd%.0s' {1..40})"
refuses "SSH 명령 끼워 넣기" env SSH_ORIGINAL_COMMAND="fe $good; touch $work/pwned" deploy/deploy.sh --ssh fe
[[ ! -e $work/pwned ]]
refuses "FE 키로 BE 배포" env SSH_ORIGINAL_COMMAND="be $good" deploy/deploy.sh --ssh fe
refuses "빈 SSH 명령" env SSH_ORIGINAL_COMMAND= deploy/deploy.sh --ssh fe
(
    exec 7>deploy/.deploy.lock
    flock 7
    refuses "다른 배포 진행 중" env DEPLOY_LOCK_WAIT=1 deploy/deploy.sh fe "$next"
)
# deploy.sh가 안 쓰는 태그를 지우므로 쓰기 직전에 붙인다
docker tag smoke-fe:next "$fe:$next"
docker tag smoke-be:next "$be:$next"
SSH_ORIGINAL_COMMAND="fe $next" deploy/deploy.sh --ssh fe
SSH_ORIGINAL_COMMAND="deploy/deploy.sh be $next" deploy/deploy.sh --ssh be
expect "영수증 이미지 보존" "$(code "${auth[@]}" "$base/api/v1/trips/$trip/receipts/$receipt/image")" 200

section "SSH 배포"
# release.yml과 같은 옵션으로, 안내서의 authorized_keys 줄을 거쳐 실제 sshd에 접속한다
ssh_dir=$work/ssh
mkdir -m 700 "$ssh_dir"
ssh-keygen -q -t ed25519 -N '' -f "$ssh_dir/host"
ssh-keygen -q -t ed25519 -N '' -f "$ssh_dir/client"
echo "command=\"$PWD/deploy/deploy.sh --ssh fe\",restrict $(cat "$ssh_dir/client.pub")" >"$ssh_dir/authorized_keys"
sed "s/AllowUsers deploy/AllowUsers $USER/; s/^Port 22$/Port 2200/" deploy/sshd/60-tbp-deploy.conf >"$ssh_dir/sshd_config"
sudo mkdir -p /run/sshd
# StrictModes: 임시 폴더(/tmp)는 소유자 검사를 통과하지 못한다
sudo /usr/sbin/sshd -f "$ssh_dir/sshd_config" -h "$ssh_dir/host" \
    -o UsePAM=yes -o StrictModes=no -o "AuthorizedKeysFile=$ssh_dir/authorized_keys" -o PidFile=none
echo "[127.0.0.1]:2222 $(cut -d' ' -f1,2 "$ssh_dir/host.pub")" >"$ssh_dir/known_hosts"
echo "[127.0.0.1]:2222 $(cut -d' ' -f1,2 "$ssh_dir/client.pub")" >"$ssh_dir/wrong_hosts"
remote() {
    local hosts=$1
    shift
    ssh -i "$ssh_dir/client" -p 2222 -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=20 \
        -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$ssh_dir/$hosts" "$USER@127.0.0.1" "$@"
}
remote known_hosts "fe $next"
refuses "SSH로 다른 명령" remote known_hosts "cat $PWD/deploy/.env"
refuses "SSH로 셸 열기" remote known_hosts
refuses "호스트 키가 다른 서버" remote wrong_hosts "fe $next"

section "깨진 이미지와 되돌리기"
docker tag smoke-be:broken "$be:$broken"
docker tag smoke-fe:broken "$fe:$broken"
refuses "깨진 백엔드" deploy/deploy.sh be "$broken"
grep -q "되돌렸습니다" "$work/refused"
refuses "깨진 FE" deploy/deploy.sh fe "$broken"
grep -q "되돌렸습니다" "$work/refused"
expect "되돌린 태그" "$(grep _TAG= deploy/.tags.env | grep -v PREVIOUS | sort | xargs)" "BE_TAG=$next FE_TAG=$next"
expect "되돌린 뒤 API" "$(code "${auth[@]}" "$base/api/v1/users/me")" 200
expect "되돌린 뒤 화면" "$(code "$base/")" 200

section "백업"
old=db/tripbudgetplanner-20200101T000000Z.sql.gz
recent=db/tripbudgetplanner-$(date -u -d '-2 days' +%Y%m%d)T000000Z.sql.gz
for name in "$old" "${old/0101T/0102T}" "$recent" "${recent/000000Z/000001Z}" db/not-ours.txt; do echo x >"$FAKE_OCI_DIR/$name"; done
(while :; do ps -eo args; done >"$work/ps" 2>/dev/null) &
watcher=$!
deploy/backup-db.sh >"$work/backup.log" 2>&1 || fail "$(cat "$work/backup.log")"
kill "$watcher"
cat "$work/backup.log"
grep -q mysqldump "$work/ps"
grep -qF -e "$backup_password" -e "$app_password" "$work/ps" "$work/backup.log" && fail "비밀번호가 프로세스 목록이나 로그에 보임"
ok "프로세스 목록과 로그에 비밀번호 없음"
[[ ! -e $FAKE_OCI_DIR/$old && -e $FAKE_OCI_DIR/$recent && -e $FAKE_OCI_DIR/db/not-ours.txt ]]
ok "보관 기간이 지난 것만 삭제"

section "복원"
checksums() {
    local table
    for table in $(sql -e "SELECT table_name FROM information_schema.tables WHERE table_schema='$1' ORDER BY 1"); do
        sql -e "CHECKSUM TABLE \`$1\`.\`$table\`" | sed "s/^$1\.//" | tr '\t' '='
    done
}
refuses "운영 DB를 옵션 없이" deploy/restore-db.sh latest --database tripbudgetplanner
refuses "백엔드가 켜진 운영 DB" deploy/restore-db.sh latest --database tripbudgetplanner --overwrite
refuses "확인 입력이 다름" bash -c 'echo yes | deploy/restore-db.sh latest --database restore_check'
expect "거부 뒤 새 DB 없음" "$(sql -e "SHOW DATABASES LIKE 'restore_check'" | wc -l)" 0
refuses "손상된 백업" bash -c "echo mysql/restore_check | deploy/restore-db.sh $recent --database restore_check"
deploy/dc.sh stop backend
rm "$FAKE_OCI_DIR"/db/*.gz
deploy/backup-db.sh
echo mysql/restore_check | deploy/restore-db.sh latest --database restore_check
checksums tripbudgetplanner >"$work/live"
checksums restore_check >"$work/restored"
diff "$work/live" "$work/restored"
grep -q '^users=[1-9]' "$work/restored"
ok "테이블 $(wc -l <"$work/live")개의 내용이 원본과 같음"
sql tripbudgetplanner -e "UPDATE users SET nickname='damaged'; CREATE TABLE leftover (id INT PRIMARY KEY)"
echo mysql/tripbudgetplanner | deploy/restore-db.sh latest --database tripbudgetplanner --overwrite
deploy/deploy.sh be "$next"
expect "복원 뒤 사용자" "$(code "${auth[@]}" "$base/api/v1/users/me") $(jq -r .nickname "$work/body")" "200 smoke"
expect "백업 뒤에 생긴 테이블" "$(sql tripbudgetplanner -e "SHOW TABLES LIKE 'leftover'" | wc -l)" 0

section "DB 장애"
deploy/dc.sh logs backend --no-color 2>&1 | grep -E 'WARN|ERROR' | cut -c1-220 || true
deploy/dc.sh --profile mysql stop mysql
for _ in {1..60}; do
    health=$(docker inspect -f '{{.State.Health.Status}}' tripbudgetplanner-backend-1)
    [[ $health == unhealthy ]] && break
    sleep 3
done
expect "DB가 끊긴 백엔드 상태" "$health" unhealthy

printf '\n모두 통과\n'
