#!/usr/bin/env bash
# smoke.sh 전용 가짜 oci 명령. 객체를 $FAKE_OCI_DIR 아래 파일로 둔다. 실제 클라우드에 접속하지 않는다.
set -euo pipefail
[[ $1 == os && $2 == object ]]
action=$3
shift 3
name='' file='' prefix=''
while (($#)); do
    case $1 in
        --name | --object-name) name=$2; shift 2 ;;
        --file) file=$2; shift 2 ;;
        --prefix) prefix=$2; shift 2 ;;
        --auth) [[ $2 == instance_principal ]]; shift 2 ;;
        --bucket-name) [[ $2 == smoke-bucket ]]; shift 2 ;;
        --output | --content-type) shift 2 ;;
        --all | --force) shift ;;
        *) echo "fake-oci: 모르는 인자 $1" >&2; exit 2 ;;
    esac
done
case $action in
    put) mkdir -p "$(dirname "$FAKE_OCI_DIR/$name")"; cp "$file" "$FAKE_OCI_DIR/$name"; echo '{}' ;;
    get) cp "$FAKE_OCI_DIR/$name" "$file" ;;
    delete) rm "$FAKE_OCI_DIR/$name" ;;
    list)
        (cd "$FAKE_OCI_DIR" && find . -type f -printf '%P\t%s\n') \
            | jq -R -s --arg prefix "$prefix" \
                '{data: [split("\n")[] | select(length > 0) | split("\t") | {name: .[0], size: (.[1] | tonumber)} | select(.name | startswith($prefix))]}'
        ;;
    *) exit 2 ;;
esac
