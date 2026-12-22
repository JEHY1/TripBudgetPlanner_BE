#!/usr/bin/env bash
# 배포 구성을 실제 컨테이너로 끝까지 확인한다(CI 전용, linux/arm64). 임시 MySQL, 임시 정적 파일, 가짜 Object Storage를 쓴다.
#
#   deploy/test/smoke.sh          기본 구성(Oracle). 가짜 oci 명령
#   deploy/test/smoke.sh small    2GB 서버 구성(AWS). 모든 컨테이너와 배포, 백업 명령을 합쳐 메모리 1450MB, 스왑 없음으로 묶는다.
#                                 S3는 S3Mock과 실제 aws CLI, IAM 역할과 OCR은 fake-aws.py를 쓴다
#
# deploy/.env와 운영과 같은 이름의 볼륨을 만들므로 운영 VM이나 개발 PC에서 실행하지 않는다.
# shellcheck disable=SC2016 # 비밀번호의 $는 글자 그대로다
set -Eeuo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
size=${1:-default}
[[ $size == default || $size == small ]]
[[ ${CI:-} == true && ! -e deploy/.env ]] || { echo "CI에서만 실행합니다." >&2; exit 1; }

work=$(mktemp -d)
export FAKE_OCI_DIR=$work/bucket DB_ADMIN_USERNAME=root DB_ADMIN_PASSWORD='Root#1 "pa$s'
mkdir -p "$FAKE_OCI_DIR/db"
# SSH 강제 명령의 기본 PATH에서도 찾는지 보려고 안내서의 설치 위치에 둔다
sudo install -m 0755 deploy/test/fake-oci.sh /usr/local/bin/oci

slice=/sys/fs/cgroup/tbp.slice
memory_limit=1450M
# EC2의 400MB 남짓은 OS와 Docker 몫으로 남긴다
helpers=()
trap '[[ ${#helpers[@]} -eq 0 ]] || kill "${helpers[@]}" 2>/dev/null || true' EXIT

section() { printf '\n== %s\n' "$*"; }
ok() { echo "  ok: $*"; }
fail() {
    trap - ERR
    echo "  실패: $*" >&2
    cat "$work/refused" deploy/.deploy.log >&2 2>/dev/null || true
    deploy/dc.sh --profile mysql ps -a >&2 || true
    echo "80, 443 포트를 쓰는 프로세스:" >&2
    sudo ss -Htlnp '( sport = :80 or sport = :443 )' >&2 || true
    cat "$slice/memory.events" "$work/memory.json" >&2 2>/dev/null || true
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

if [[ $size == small ]]; then
    section "2GB 서버 흉내"
    # 이미지와 큰 사진은 메모리를 묶기 전에 만든다(EC2에서는 빌드하지 않는다)
    sudo apt-get install -y -qq webp libjpeg-turbo-progs >/dev/null
    python3 - "$work" <<'PY'
import random, struct, sys, zlib
random.seed(1)
def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
for name, width, height in (("12mp", 4000, 3000), ("40mp", 7900, 5000)):
    rows = [bytes(random.choices(range(168, 232), k=width * 3)) for _ in range(61)]
    with open(f"{sys.argv[1]}/{name}.ppm", "wb") as out:
        out.write(b"P6\n%d %d\n255\n" % (width, height))
        for y in range(height):
            out.write(rows[y % 61])
# 화소 제한을 넘는 사진(1억 800만). 파일은 작지만 펼치면 backend 상한을 넘는다
with open(f"{sys.argv[1]}/over.ppm", "wb") as out:
    out.write(b"P6\n12000 9000\n255\n" + b"\xff" * (12000 * 9000 * 3))
row = b"\0" + b"\xff" * (7900 * 3)
with open(f"{sys.argv[1]}/40mp.png", "wb") as out:
    out.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 7900, 5000, 8, 2, 0, 0, 0))
              + chunk(b"IDAT", zlib.compress(row * 5000)) + chunk(b"IEND", b""))
# over: 화소 초과, wide: 화소 수는 한도와 같지만 한 줄을 펼치는 데 수백 MB가 든다
for name, width, height, color, size in (("over", 12000, 9000, 2, 3), ("wide", 40_000_000, 1, 6, 4)):
    with open(f"{sys.argv[1]}/{name}.png", "wb") as out:
        out.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, color, 0, 0, 0))
                  + chunk(b"IDAT", zlib.compress((b"\0" + b"\xff" * (width * size)) * height)) + chunk(b"IEND", b""))
PY
    cwebp -quiet -q 60 "$work/12mp.ppm" -o "$work/12mp.webp"
    cwebp -quiet -q 60 "$work/40mp.ppm" -o "$work/40mp.webp"
    cjpeg -quality 60 "$work/12mp.ppm" >"$work/12mp.jpg"
    cjpeg -quality 60 -progressive "$work/40mp.ppm" >"$work/40mp.jpg"
    cwebp -quiet -q 60 "$work/over.ppm" -o "$work/over.webp"
    cjpeg -quality 60 -progressive "$work/over.ppm" >"$work/over.jpg"
    rm "$work"/*.ppm
    # 캔버스는 8x8로 적고 실제 프레임은 큰 WebP
    python3 - "$work" <<'PY'
import struct, sys
frame = open(f"{sys.argv[1]}/over.webp", "rb").read()[12:]
body = b"WEBPVP8X" + struct.pack("<IIHBHB", 10, 0, 7, 0, 7, 0) + frame
open(f"{sys.argv[1]}/hidden.webp", "wb").write(b"RIFF" + struct.pack("<I", len(body)) + body)
PY
    ls -l "$work"/*mp.* "$work"/{over,wide,hidden}.*
    for image in mysql:9.7 curlimages/curl:latest adobe/s3mock:5.2.3; do docker pull --quiet "$image"; done

    printf '[Slice]\nMemoryMax=%s\nMemorySwapMax=0\n' "$memory_limit" | sudo tee /etc/systemd/system/tbp.slice >/dev/null
    sudo systemctl daemon-reload
    sudo systemctl start tbp.slice
    [[ -f /etc/docker/daemon.json ]] || echo '{}' | sudo tee /etc/docker/daemon.json >/dev/null
    jq '. + {"cgroup-parent": "tbp.slice"}' /etc/docker/daemon.json >"$work/daemon.json"
    sudo cp "$work/daemon.json" /etc/docker/daemon.json
    sudo systemctl restart docker

    # 흉내 내는 AWS 쪽은 서버 메모리에 넣지 않는다
    python3 deploy/test/fake-aws.py 8099 "$work/aws.log" &
    helpers+=($!)
    python3 deploy/test/memory-sampler.py "$slice" "$work/memory.json" &
    helpers+=($!)
    docker run -d --rm --name smoke-s3 -p 9090:9090 --cgroup-parent system.slice adobe/s3mock:5.2.3 >/dev/null
    sudo mkdir "$slice/tools"
    echo $$ | sudo tee "$slice/tools/cgroup.procs" >/dev/null
    expect "메모리 상한(바이트)" "$(cat "$slice/memory.max")" $((${memory_limit%M} * 1024 * 1024))
    expect "스왑 상한" "$(cat "$slice/memory.swap.max")" 0

    unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_PROFILE AWS_EC2_METADATA_DISABLED
    export AWS_ENDPOINT_URL=http://127.0.0.1:9090 AWS_EC2_METADATA_SERVICE_ENDPOINT=http://127.0.0.1:8099
    aws --version
    for _ in {1..30}; do curl -s -o /dev/null "$AWS_ENDPOINT_URL" && break; sleep 1; done
    for bucket in smoke-bucket smoke-receipts; do aws --region ap-northeast-2 s3 mb "s3://$bucket"; done
    # 컨테이너에는 가짜 IMDS 주소를 넣을 자리가 없으므로 이 CI 체크아웃의 사본에만 한 줄 더한다
    sed -i 's|^      JAVA_TOOL_OPTIONS:|      AWS_EC2_METADATA_SERVICE_ENDPOINT: http://172.30.250.1:8099\n&|' deploy/compose.small.yaml
fi

# 백업 버킷을 직접 만지는 명령
bucket_put() { if [[ $size == small ]]; then echo x | aws s3 cp --only-show-errors - "s3://smoke-bucket/$1"; else echo x >"$FAKE_OCI_DIR/$1"; fi; }
bucket_has() { if [[ $size == small ]]; then aws s3api head-object --bucket smoke-bucket --key "$1" >/dev/null 2>&1; else [[ -e $FAKE_OCI_DIR/$1 ]]; fi; }
bucket_clear() {
    if [[ $size == small ]]; then aws s3 rm --only-show-errors --recursive --exclude '*' --include '*.gz' s3://smoke-bucket/db/; else rm "$FAKE_OCI_DIR"/db/*.gz; fi
}
bucket_get_latest() {
    if [[ $size == small ]]; then
        aws s3 cp --only-show-errors "s3://smoke-bucket/db/$(aws s3 ls s3://smoke-bucket/db/ | awk '/\.gz$/ { print $4 }' | sort | tail -n 1)" "$1"
    else
        cp "$(find "$FAKE_OCI_DIR/db" -name '*.gz' | sort | tail -n 1)" "$1"
    fi
}
backup_count() {
    if [[ $size == small ]]; then aws s3 ls s3://smoke-bucket/db/ | grep -c '\.gz$' || true; else find "$FAKE_OCI_DIR/db" -name '*.gz' | wc -l; fi
}
container() { docker inspect -f "$2" "tripbudgetplanner-$1-1"; }
no_oom() {
    [[ $size == small ]] || return 0
    expect "OOM 종료 횟수($1)" "$(sed -n 's/^oom_kill //p' "$slice/memory.events")" 0
}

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
if [[ $size == small ]]; then
    sed -i '/^RECEIPT_STORAGE_TYPE=/d' deploy/.env
    cat >>deploy/.env <<'ENV'
SERVER_SIZE=small
BACKUP_STORAGE=s3
RECEIPT_STORAGE_TYPE=s3
RECEIPT_S3_BUCKET=smoke-receipts
RECEIPT_S3_ENDPOINT=http://172.30.250.1:9090
RECEIPT_S3_PATH_STYLE=true
RECEIPT_OCR_PROVIDER=azure
AZURE_DOCINTEL_ENDPOINT=http://172.30.250.1:8099
AZURE_DOCINTEL_KEY=smoke
ENV
fi
chmod 600 deploy/.env
deploy/dc.sh config --quiet
expect "기본으로 켜지는 서비스" "$(deploy/dc.sh config --services | sort | xargs)" "backend web"

# 일부 GitHub 러너는 127.0.0.2:443에 자기 프록시(outbound-proxy)를 띄워 두어 0.0.0.0:443을 열 수 없다.
# 운영 설정이 여는 주소를 먼저 확인하고, 이 CI 체크아웃의 사본에서만 겹치지 않는 127.0.0.1:443을 연다
expect "운영 설정의 공개 포트" "$(deploy/dc.sh config --format json \
    | jq -r '.services.web.ports[] | "\(.host_ip):\(.published)->\(.target)/\(.protocol)"' | sort | xargs)" \
    "0.0.0.0:443->443/tcp 0.0.0.0:80->80/tcp"
sed -i 's|"0\.0\.0\.0:443:443"|"127.0.0.1:443:443"|' deploy/compose.yaml

expect "백엔드 메모리 상한" "$(deploy/dc.sh config --format json | jq -r .services.backend.mem_limit)" \
    "$([[ $size == small ]] && echo 1048576000 || echo 3221225472)"
sed 's/^SERVER_SIZE=.*//; $aSERVER_SIZE=tiny' deploy/.env >"$work/tiny.env"
refuses "모르는 SERVER_SIZE" env TINY="$work/tiny.env" bash -c 'source deploy/lib.sh; ENV_FILE=$TINY; dc config --quiet'

section "대체 DB와 계정"
deploy/dc.sh --profile mysql up -d --wait mysql
deploy/init-db.sh
deploy/init-db.sh >/dev/null
ok "init-db.sh를 다시 실행해도 성공"

section "첫 배포"
deploy/deploy.sh be "$good" | tee "$work/deploy.out"
grep -q "DB가 비어 있어 백업하지 않았습니다" "$work/deploy.out"
deploy/deploy.sh fe "$good"
expect "빈 DB의 첫 배포가 만든 백업" "$(backup_count)" 0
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
expect "Caddy 공개 포트" "$(docker port tripbudgetplanner-web-1 | sort | xargs)" "443/tcp -> 127.0.0.1:443 80/tcp -> 0.0.0.0:80"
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

if [[ $size == small ]]; then
    section "메모리를 많이 쓰는 경로"
    # 40MP 사진 검증, 40MP WebP → JPEG 변환, S3 저장, DB 백업을 한꺼번에 한다
    started=$(container backend '{{.State.StartedAt}}')
    send() { # 번호 파일 MIME
        curl -s -o "$work/heavy.$1" -w '%{http_code}' "${auth[@]}" -H "Idempotency-Key: $(uuid)" \
            -F "file=@$work/$2;type=$3" "$base/api/v1/trips/$trip/receipts" >"$work/heavy.$1.code"
    }
    for round in 1 2 3; do
        deploy/backup-db.sh >"$work/backup.log" 2>&1 &
        jobs=($!)
        n=0
        for item in 40mp.webp:image/webp 40mp.webp:image/webp 40mp.jpg:image/jpeg 40mp.jpg:image/jpeg \
            40mp.png:image/png 40mp.png:image/png 12mp.webp:image/webp 12mp.jpg:image/jpeg ok.png:image/png ok.png:image/png; do
            n=$((n + 1))
            send "$n" "${item%%:*}" "${item#*:}" &
            jobs+=($!)
        done
        for job in "${jobs[@]}"; do wait "$job"; done
        for ((i = 1; i <= n; i++)); do
            [[ $(cat "$work/heavy.$i.code") == 202 ]] || fail "$round 회차 업로드 $i: $(cat "$work/heavy.$i.code" "$work/heavy.$i")"
            status=
            for _ in {1..90}; do
                code "${auth[@]}" "$base/api/v1/trips/$trip/receipts/$(jq -r .id "$work/heavy.$i")" >/dev/null
                status=$(jq -r .status "$work/body")
                [[ $status == UPLOADED || $status == PROCESSING ]] || break
                sleep 1
            done
            [[ $status == REVIEW_REQUIRED ]] || fail "$round 회차 업로드 $i 처리 결과: $(cat "$work/body")"
        done
        ok "$round 회차: 동시 업로드 ${n}건과 백업. 메모리 최댓값(MiB) $(cat "$work/memory.json")"
    done
    # 화소 제한을 넘는 사진은 펼치기 전에 거절하고 아무것도 남기지 않는다
    kept() { echo "$(sql tripbudgetplanner -e 'SELECT COUNT(*) FROM receipts') $(aws s3 ls --recursive s3://smoke-receipts | wc -l)"; }
    before=$(kept)
    jobs=()
    n=100
    for item in over.webp:image/webp over.jpg:image/jpeg over.png:image/png wide.png:image/png hidden.webp:image/webp \
        over.webp:image/webp over.jpg:image/jpeg over.png:image/png wide.png:image/png hidden.webp:image/webp; do
        n=$((n + 1))
        send "$n" "${item%%:*}" "${item#*:}" &
        jobs+=($!)
    done
    for job in "${jobs[@]}"; do wait "$job"; done
    for ((i = 101; i <= n; i++)); do
        expect "화소 초과 업로드 $((i - 100))" "$(cat "$work/heavy.$i.code") $(jq -r .code "$work/heavy.$i")" "413 IMAGE_DIMENSIONS_TOO_LARGE"
    done
    expect "거절 뒤 영수증 행과 S3 객체 수" "$(kept)" "$before"
    expect "JPEG로 OCR에 보낸 횟수(WebP 변환 9, 원본 JPEG 9)" "$(grep -c "^jpeg" "$work/aws.log")" 18
    grep -q '^role 172.30.250.20$' "$work/aws.log"
    ok "백엔드 컨테이너가 IMDSv2로 IAM 역할 자격 증명을 받아 S3 사용"
    expect "백엔드가 다시 시작되지 않음" "$(container backend '{{.RestartCount}} {{.State.StartedAt}}')" "0 $started"
    expect "S3에서 이미지 읽기" "$(code "${auth[@]}" "$base/api/v1/trips/$trip/receipts/$(jq -r .id "$work/heavy.1")/image")" 200
    no_oom "부하 뒤"
fi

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
SSH_ORIGINAL_COMMAND="fe $next" deploy/deploy.sh --ssh fe

section "배포 직전 백업"
before=$(backup_count)
expect "fe 배포는 백업하지 않음(부하 시험의 백업만 있음)" "$before" "$([[ $size == small ]] && echo 3 || echo 0)"
deploy/deploy.sh be "$good" | tee "$work/deploy.out"
grep -q "이미 실행 중인 버전이라 DB를 백업하지 않습니다" "$work/deploy.out"
expect "같은 SHA 재배포 뒤 백업 수" "$(backup_count)" "$before"
docker tag smoke-be:next "$be:$next"
backend_state() { container backend '{{.Id}} {{.State.StartedAt}} {{.Config.Image}}'; cat deploy/.tags.env; }
# 공개 Actions 로그로 나가는 출력에 백업 상세가 없는지 본다
no_details() {
    if grep -E 'smoke-bucket|no-such-bucket|/tripbudgetplanner-[0-9]|\.sql\.gz|Access denied|Traceback' "$1"; then fail "배포 출력에 백업 상세가 보임"; fi
    ok "배포 출력에 백업 상세 없음"
}
state=$(backend_state)
cp deploy/.env "$work/env"
sed -i 's/^BACKUP_BUCKET=.*/BACKUP_BUCKET=no-such-bucket/' deploy/.env
refuses "버킷 오류로 백업 실패" deploy/deploy.sh be "$next"
grep -q "DB 백업에 실패해 배포를 멈췄습니다.*\.deploy\.log" "$work/refused"
no_details "$work/refused"
grep -q "배포 전 백업 실패" deploy/.deploy.log
expect "백업 실패 뒤 backend" "$(backend_state)" "$state"
cp "$work/env" deploy/.env
(
    exec 6>deploy/.backup.lock
    flock 6
    refuses "수동 백업은 기다리지 않음" timeout 10 deploy/backup-db.sh
    grep -q "다른 백업이 진행 중입니다" "$work/refused"
    refuses "기다려도 안 끝나는 백업" env DEPLOY_BACKUP_LOCK_WAIT=2 deploy/deploy.sh be "$next" 6>&-
    grep -q "다른 백업이 진행 중입니다" deploy/.deploy.log
    refuses "백업 시간 초과" env DEPLOY_BACKUP_TIMEOUT=2 deploy/deploy.sh be "$next" 6>&-
    grep -q "종료 코드 124" deploy/.deploy.log
)
expect "잠금과 시간 초과 뒤 backend" "$(backend_state)" "$state"
expect "실패한 배포가 만든 백업" "$(backup_count)" "$before"
sed -i 's/^BACKUP_BUCKET=.*/BACKUP_BUCKET=/' deploy/.env
SSH_ORIGINAL_COMMAND="deploy/deploy.sh be $next" deploy/deploy.sh --ssh be | tee "$work/deploy.out"
grep -q "^::warning::DB를 백업하지 않고 배포합니다" "$work/deploy.out"
expect "BACKUP_BUCKET이 없을 때 배포한 이미지" "$(container backend '{{.Config.Image}}')" "$be:$next"
expect "BACKUP_BUCKET이 없을 때 백업 수" "$(backup_count)" "$before"
cp "$work/env" deploy/.env
expect "영수증 이미지 보존" "$(code "${auth[@]}" "$base/api/v1/trips/$trip/receipts/$receipt/image")" 200

section "SSH 배포"
# release.yml과 같은 옵션으로, 안내서의 authorized_keys 줄을 거쳐 실제 sshd에 접속한다
ssh_dir=$work/ssh
mkdir -m 700 "$ssh_dir"
ssh-keygen -q -t ed25519 -N '' -f "$ssh_dir/host"
ssh-keygen -q -t ed25519 -N '' -f "$ssh_dir/client"
ssh-keygen -q -t ed25519 -N '' -f "$ssh_dir/client-be"
# BE 키의 앞부분은 가짜 저장소 주소다. PATH는 넘기지 않아 oci, aws를 sshd가 준 PATH에서 찾아야 한다
{
    echo "command=\"$PWD/deploy/deploy.sh --ssh fe\",restrict $(cat "$ssh_dir/client.pub")"
    echo "command=\"FAKE_OCI_DIR=$FAKE_OCI_DIR AWS_ENDPOINT_URL=${AWS_ENDPOINT_URL:-} AWS_EC2_METADATA_SERVICE_ENDPOINT=${AWS_EC2_METADATA_SERVICE_ENDPOINT:-} CURL_CA_BUNDLE=$CURL_CA_BUNDLE $PWD/deploy/deploy.sh --ssh be\",restrict $(cat "$ssh_dir/client-be.pub")"
} >"$ssh_dir/authorized_keys"
sed "s/AllowUsers deploy/AllowUsers $USER/; s/^Port 22$/Port 2200/" deploy/sshd/60-tbp-deploy.conf >"$ssh_dir/sshd_config"
sudo mkdir -p /run/sshd
# StrictModes: 임시 폴더(/tmp)는 소유자 검사를 통과하지 못한다
sudo /usr/sbin/sshd -f "$ssh_dir/sshd_config" -h "$ssh_dir/host" \
    -o UsePAM=yes -o StrictModes=no -o "AuthorizedKeysFile=$ssh_dir/authorized_keys" -o PidFile=none
echo "[127.0.0.1]:2222 $(cut -d' ' -f1,2 "$ssh_dir/host.pub")" >"$ssh_dir/known_hosts"
echo "[127.0.0.1]:2222 $(cut -d' ' -f1,2 "$ssh_dir/client.pub")" >"$ssh_dir/wrong_hosts"
remote_key=client remote_prefix=()
remote() {
    local hosts=$1
    shift
    "${remote_prefix[@]}" ssh -i "$ssh_dir/$remote_key" -p 2222 -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=20 \
        -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$ssh_dir/$hosts" "$USER@127.0.0.1" "$@"
}
remote known_hosts "fe $next"
refuses "SSH로 다른 명령" remote known_hosts "cat $PWD/deploy/.env"
refuses "SSH로 셸 열기" remote known_hosts
refuses "호스트 키가 다른 서버" remote wrong_hosts "fe $next"

# 다른 백업이 끝나기를 기다리는 동안 접속이 끊겨도 VM에서 백업과 배포를 끝까지 한다
docker tag "$be:$next" "$be:$good"
before=$(backup_count)
exec 6>deploy/.backup.lock
flock 6
remote_key=client-be
remote_prefix=(timeout --signal=KILL 15)
remote known_hosts "be $good" </dev/null >"$work/cut.out" 2>&1 6>&- && fail "끊긴 접속이 성공으로 끝남"
remote_key=client remote_prefix=()
grep -q "DB를 백업합니다" "$work/cut.out"
expect "접속이 끊긴 뒤 기다리는 동안 backend" "$(container backend '{{.Config.Image}}')" "$be:$next"
flock -n deploy/.deploy.lock true && fail "접속이 끊기자 배포가 멈춤"
exec 6>&-
flock -w 300 deploy/.deploy.lock true
cat deploy/.deploy.log
expect "접속이 끊긴 배포의 결과" "$(container backend '{{.Config.Image}} {{.State.Health.Status}}')" "$be:$good healthy"
expect "다른 백업을 기다린 뒤 만든 백업" "$(backup_count)" $((before + 1))
docker tag smoke-be:next "$be:$next"
deploy/deploy.sh be "$next" | tee "$work/deploy.out"
grep -q "DB 백업 완료" "$work/deploy.out"
no_details "$work/deploy.out"
expect "배포가 만든 백업" "$(backup_count)" $((before + 2))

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
for name in "$old" "${old/0101T/0102T}" "$recent" "${recent/000000Z/000001Z}" db/not-ours.txt; do bucket_put "$name"; done
(while :; do ps -eo args; done >"$work/ps" 2>/dev/null) &
watcher=$!
deploy/backup-db.sh >"$work/backup.log" 2>&1 || fail "$(cat "$work/backup.log")"
kill "$watcher"
cat "$work/backup.log"
grep -q mysqldump "$work/ps"
grep -qF -e "$backup_password" -e "$app_password" "$work/ps" "$work/backup.log" && fail "비밀번호가 프로세스 목록이나 로그에 보임"
ok "프로세스 목록과 로그에 비밀번호 없음"
if bucket_has "$old"; then fail "오래된 백업이 남음"; fi
bucket_has "$recent"
bucket_has db/not-ours.txt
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
bucket_clear
deploy/backup-db.sh
echo mysql/restore_check | deploy/restore-db.sh latest --database restore_check
checksums tripbudgetplanner >"$work/live"
checksums restore_check >"$work/restored"
diff "$work/live" "$work/restored"
grep -q '^users=[1-9]' "$work/restored"
ok "테이블 $(wc -l <"$work/live")개의 내용이 원본과 같음"
# 다른 서버로 옮길 때처럼 내려받은 파일에서 복원한다
bucket_get_latest "$work/local.sql.gz"
echo mysql/restore_local | deploy/restore-db.sh "$work/local.sql.gz" --database restore_local
checksums restore_local | diff "$work/live" -
ok "내려받은 파일에서 복원"
sql tripbudgetplanner -e "UPDATE users SET nickname='damaged'; CREATE TABLE leftover (id INT PRIMARY KEY)"
echo mysql/tripbudgetplanner | deploy/restore-db.sh latest --database tripbudgetplanner --overwrite
deploy/deploy.sh be "$next"
expect "복원 뒤 사용자" "$(code "${auth[@]}" "$base/api/v1/users/me") $(jq -r .nickname "$work/body")" "200 smoke"
expect "백업 뒤에 생긴 테이블" "$(sql tripbudgetplanner -e "SHOW TABLES LIKE 'leftover'" | wc -l)" 0

if [[ $size == small ]]; then
    section "메모리 측정"
    no_oom "전체"
    for service in web backend mysql; do
        expect "$service 재시작 횟수" "$(container "$service" '{{.RestartCount}} {{.State.OOMKilled}}')" "0 false"
    done
    {
        echo "### 2GB 서버 구성 메모리 최댓값 (상한 합계 $memory_limit, 스왑 없음, OOM 종료 0회)"
        echo
        echo "| 대상 | 회수할 수 없는 메모리(MiB) | 사용량(MiB) |"
        echo "|---|---|---|"
        jq -r 'to_entries[] | "| \(.key) | \(.value.anon) | \(.value.used) |"' "$work/memory.json"
        echo
        echo "상한에 닿아 캐시를 회수한 횟수: $(sed -n 's/^max //p' "$slice/memory.events")"
        echo
        echo "서버 밖 Docker 프로세스 RSS(MiB): $(ps -C dockerd,containerd,containerd-shim-runc-v2,docker-proxy -o rss= | awk '{ s += $1 } END { printf "%d", s / 1024 }')"
    } | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
    docker stats --no-stream
fi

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
