#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
db=gooci-local-05b145ca67-db
api=gooci-local-05b145ca67-api
compose=(docker compose -f compose.yanwei.local.yaml)
case "${1:-}" in
  init)
    for f in yanwei-db.env.local yanwei-launch.env.local; do
      git check-ignore -q "$f" && [[ ! -e "$f" && ! -L "$f" ]] || exit 1
    done
    set -C
    printf '%s' "$(openssl rand -hex 32)" > yanwei-db.env.local
    printf '%s' "$(openssl rand -hex 32)" > yanwei-launch.env.local
    [[ $(wc -c < yanwei-launch.env.local) -eq 64 ]] || exit 1
    # psql 在客户端加密新密码，避免把明文写入 SQL 日志。
    read -r -n 64 password < yanwei-db.env.local
    printf '%s\n%s\n' "$password" "$password" | docker exec -i "$db" sh -ec 'PGPASSWORD="$POSTGRES_PASSWORD" psql -wX -v ON_ERROR_STOP=1 -U postgres -d yanwei_pg -c "\\password yanwei_rw"'
    unset password
    ;;
  start)
    if lsof -nP -iTCP:20003 -sTCP:LISTEN; then exit 1; fi
    "${compose[@]}" up -d --no-recreate yanwei-api
    ;;
  sync)
    read -r -n 64 launch < yanwei-launch.env.local
    [[ "$launch" =~ ^[0-9a-f]{64}$ ]] || exit 1
    printf 'gooci.yanwei-launch-secret=%s\n' "$launch" | docker exec -i "$api" sh -ec 'umask 077; set -C; test "$PWD" = /; test ! -e /application.properties; dd of=/application.properties bs=512 status=none conv=excl'
    unset launch
    docker restart "$api"
    ;;
  *) exit 2;;
esac
