#!/usr/bin/env bash
# Place this script and the delivery files in /opt/gooci-dsh. No Compose is required.
set -Eeuo pipefail
umask 077
BASE=$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
NAME=gooci-dsh
OWNER_LABEL=gooci-dsh-docker.sh

say() { printf '%s\n' "$*"; }
die() { say "错误：$*" >&2; exit 1; }
help_text() {
  cat <<'EOF'
sudo bash /opt/gooci-dsh/gooci-dsh-docker.sh <命令>
  load [镜像.tar.gz]           校验并离线导入，默认读取同目录 gooci-dsh-image.tar.gz
  update <交付目录>            校验、导入并切换新镜像，保留配置和数据
  init http://服务器IP:3081    创建空数据目录与管理员初始配置
  start | stop | restart      管理容器
  status                      状态、健康检查、当前内存
  logs [行数|--follow]         日志，默认 100 行
  doctor                      原生模块及 Bubblewrap 检测；沙箱失败返回 2
  backup                      停服备份 data/config，随后恢复原运行状态

服务器部署目录为 /opt/gooci-dsh；配置、数据和备份均位于脚本所在目录下。
默认使用 Docker 标准隔离，非 root 运行；不启用 privileged 或自动放宽权限。
Docker 不能替换宿主内核；CentOS 7 上需要实际检测。
EOF
}
image_ids() {
  local value count=0
  [[ -f $BASE/image-id.txt ]] || die '缺少交付包的 image-id.txt。'
  while IFS= read -r value || [[ -n $value ]]; do
    [[ $value =~ ^sha256:[0-9a-f]{64}$ ]] || die 'image-id.txt 格式无效。'
    count=$((count+1))
    [[ $count -le 2 ]] || die 'image-id.txt 最多包含同一镜像的两个 ID。'
    printf '%s\n' "$value"
  done <"$BASE/image-id.txt"
  [[ $count -gt 0 ]] || die 'image-id.txt 不能为空。'
}
matches_image_id() {
  local candidates candidate
  candidates=$(image_ids) || return 1
  while IFS= read -r candidate; do
    if [[ $candidate == "$1" ]]; then return 0; fi
  done <<<"$candidates"
  return 1
}
need_image() {
  local candidates candidate
  candidates=$(image_ids) || return 1
  IMAGE=
  while IFS= read -r candidate; do
    if docker image inspect "$candidate" >/dev/null 2>&1; then IMAGE=$candidate; break; fi
  done <<<"$candidates"
  [[ -n $IMAGE ]] || die '镜像尚未导入，请先执行 load。'
  [[ $(docker image inspect --format '{{.Architecture}}' "$IMAGE") == amd64 ]] || die '此交付包应为 linux/amd64 镜像。'
}
exists() { docker container inspect "$NAME" >/dev/null 2>&1; }
managed() {
  exists || die '容器尚未创建，请先执行 start。'
  [[ $(docker inspect --format '{{index .Config.Labels "io.gooci.managed-by"}}' "$NAME") == "$OWNER_LABEL" ]] || die "已有同名容器 ${NAME}，不属于本脚本。"
  [[ $(docker inspect --format '{{index .Config.Labels "io.gooci.deployment"}}' "$NAME") == "$BASE" ]] || die '容器属于其他部署目录。'
}
wait_ready() {
  local i state
  for ((i=0; i<60; i++)); do
    state=$(docker inspect --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' "$NAME")
    if [[ $state == 'running healthy' ]]; then say '服务 HTTP 健康检查通过。'; return; fi
    case "$state" in exited*|dead*) break ;; esac
    sleep 2
  done
  say '服务未通过健康检查。容器和数据已保留，请执行 logs 和 doctor 排查。' >&2
  return 1
}
load_image() {
  local archive=${1:-$BASE/gooci-dsh-image.tar.gz} expected actual
  [[ -f $archive && -f $archive.sha256 ]] || die '需要镜像归档及同名 .sha256 文件。'
  expected=$(awk 'NF {print $1}' "$archive.sha256")
  [[ $expected =~ ^[0-9a-fA-F]{64}$ ]] || die '校验文件必须只有一个 SHA-256。'
  actual=$(sha256sum "$archive" | awk '{print $1}')
  [[ $(printf '%s' "$expected" | tr 'A-F' 'a-f') == "$actual" ]] || die '镜像 SHA-256 不匹配，请重新上传。'
  docker load -i "$archive"
  need_image
  say "离线镜像已导入：$IMAGE"
}
initialize() {
  local origin=${1:-} port password
  [[ $origin =~ ^http://[a-zA-Z0-9.-]+:([0-9]+)$ ]] || die '用法：init http://服务器IP:3081（无路径）。'
  port=${BASH_REMATCH[1]}
  [[ ${#port} -le 5 ]] && (( 10#$port >= 1024 && 10#$port <= 65535 )) || die '端口范围为 1024–65535。'
  port=$((10#$port))
  [[ ! -e $BASE/data && ! -L $BASE/data && ! -e $BASE/config && ! -L $BASE/config ]] || die '已有 data/config，拒绝覆盖；不要混用裸机安装的数据目录。'
  need_image
  exists && die '已有同名容器，请先核对其归属。'
  install -d -m 700 -o 10001 -g 10001 "$BASE/data"
  install -d -m 750 -o root -g 10001 "$BASE/config"
  password=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
  cat >"$BASE/config/dsh.env" <<EOF
GOOCI_PUBLIC_ORIGIN=$origin
GOOCI_ADMIN_USERNAME=admin
GOOCI_ADMIN_PASSWORD='$password'
EOF
  chown 10001:10001 "$BASE/config/dsh.env"
  chmod 600 "$BASE/config/dsh.env"
  printf '%s\n' "$port" >"$BASE/host-port.txt"
  say "初始化完成。用 sudoedit $BASE/config/dsh.env 查看或修改初始密码。"
  say '现在执行 start；内部端口固定为 3080，外部端口由 host-port.txt 保存。'
}
configured_port() {
  local port
  [[ -f $BASE/config/dsh.env && -s $BASE/host-port.txt ]] || die '缺少 config/dsh.env 或 host-port.txt，请先检查原部署配置。'
  port=$(cat "$BASE/host-port.txt")
  [[ $port =~ ^[0-9]{4,5}$ ]] && (( 10#$port >= 1024 && 10#$port <= 65535 )) || die 'host-port.txt 中的端口无效。'
  printf '%s\n' "$port"
}
start() {
  local port
  need_image
  [[ -d $BASE/data && ! -L $BASE/data && -f $BASE/config/dsh.env ]] || die '请先执行 init。'
  port=$(configured_port)
  if exists; then
    managed
    matches_image_id "$(docker inspect --format '{{.Image}}' "$NAME")" || die '现有容器使用另一版本。请按文档备份后重建容器。'
    docker start "$NAME" >/dev/null
  else
    docker run --rm --cap-drop ALL --security-opt no-new-privileges=true "$IMAGE" native-check
    docker run -d --name "$NAME" --restart unless-stopped \
      --label "io.gooci.managed-by=$OWNER_LABEL" --label "io.gooci.deployment=$BASE" \
      --cap-drop ALL --security-opt no-new-privileges=true --pids-limit 512 \
      --log-driver json-file --log-opt max-size=20m --log-opt max-file=3 \
      -p "$port:3080" \
      -v "$BASE/data:/gooci-dsh/data:Z" \
      -v "$BASE/config:/run/gooci:ro,Z" "$IMAGE" >/dev/null
  fi
  wait_ready
  say 'Web 服务已启动；执行 doctor 单独检查本地命令沙箱。'
}
update_release() (
  # Use the installed operations script, even when incoming contains an older
  # copy. Upgrade that script separately; never overwrite a running Bash file.
  local release=${1:-} file
  local files=(gooci-dsh-image.tar.gz gooci-dsh-image.tar.gz.sha256 image-id.txt image-tag.txt README.md)
  [[ -n $release && -d $release ]] || die '用法：update /opt/gooci-dsh/incoming-版本号'
  release=$(CDPATH= cd -- "$release" && pwd -P)
  [[ $release != "$BASE" ]] || die '请把新交付文件放在独立目录，再执行 update。'
  configured_port >/dev/null
  [[ ! -L $BASE/data && ( ! -e $BASE/data || -d $BASE/data ) ]] || die 'data 必须是普通目录，不能是符号链接或文件。'
  for file in "${files[@]}"; do
    [[ -f $release/$file && ! -L $release/$file ]] || die "交付文件缺失或不是普通文件：$release/$file"
    [[ ! -L $BASE/$file && ( ! -e $BASE/$file || -f $BASE/$file ) ]] || die "部署目标不是普通文件：$BASE/$file"
  done
  if exists; then managed; fi

  # Stage on the same filesystem before stopping the old container. A failed
  # copy, checksum, import or native check leaves the existing service intact.
  # Not local: Bash may unwind function locals before running EXIT on failure.
  # This variable is still isolated by the function's subshell.
  update_stage=$(mktemp -d "$BASE/.update.XXXXXX")
  trap 'rm -rf -- "$update_stage"' EXIT
  for file in "${files[@]}"; do cp -- "$release/$file" "$update_stage/$file"; done
  say '正在校验并导入新镜像，随后检查目标服务器的原生运行环境...'
  (
    BASE=$update_stage
    image_ids >/dev/null
    load_image
    docker run --rm --cap-drop ALL --security-opt no-new-privileges=true "$IMAGE" native-check
  )

  say '新镜像检查通过，开始切换容器...'
  if exists; then
    managed
    docker stop -t 90 "$NAME" >/dev/null
    docker rm "$NAME" >/dev/null
  fi
  for file in "${files[@]}"; do mv -f -- "$update_stage/$file" "$BASE/$file"; done
  if [[ ! -d $BASE/data ]]; then
    install -d -m 700 -o 10001 -g 10001 "$BASE/data"
  fi
  start
  say "更新完成，当前版本：$(cat "$BASE/image-tag.txt")"
)
doctor() {
  managed
  say "宿主内核：$(uname -r)"
  docker version --format 'Docker client={{.Client.Version}}, server={{.Server.Version}}'
  docker exec "$NAME" /opt/gooci-dsh/bin/check --native-only
  if docker exec "$NAME" /opt/gooci-dsh/bin/check; then
    say '完整运行环境与命令沙箱检查通过。'
  else
    say '本地命令沙箱不可用：命令执行/终端将被拒绝；这不等于登录和模型对话不可用。' >&2
    say '请保留输出用于分析宿主内核和容器策略；脚本不会自动取消隔离。' >&2
    return 2
  fi
}
backup() {
  local running archive
  managed
  running=$(docker inspect --format '{{.State.Running}}' "$NAME")
  install -d -m 700 "$BASE/backups"
  archive="$BASE/backups/data-$(date +%Y%m%d-%H%M%S)-$$.tar.gz"
  # Always resume a previously running service, including when tar fails.
  trap 'code=$?; if [[ $running == true ]]; then docker start "$NAME" >/dev/null || true; fi; exit "$code"' EXIT
  docker stop -t 90 "$NAME" >/dev/null
  tar -czf "$archive.partial" -C "$BASE" data config host-port.txt image-id.txt image-tag.txt
  mv -- "$archive.partial" "$archive"
  sha256sum "$archive" >"$archive.sha256"
  if [[ $running == true ]]; then docker start "$NAME" >/dev/null; wait_ready; fi
  trap - EXIT
  say "完整数据备份：$archive"
}
main() {
  local command=${1:-help} arg=${2:-}
  case "$command" in help|-h|--help) help_text; return ;; esac
  [[ $EUID == 0 ]] || die '请通过 sudo 执行（用于初始化数据目录权限）。'
  [[ $(uname -s) == Linux && $(uname -m) == x86_64 ]] || die '此交付包用于 Linux x86_64。'
  command -v docker >/dev/null || die '请先准备 Docker Engine。'
  docker info >/dev/null 2>&1 || die '无法连接本机 Docker daemon。'
  [[ ! -L $BASE/.docker-operations.lock ]] || die '锁文件不能是符号链接。'
  case "$command" in
    load|init|start|stop|restart|backup|update)
      exec 9>"$BASE/.docker-operations.lock"
      flock -n 9 || die '另一个运维命令正在执行。' ;;
  esac
  case "$command" in
    load) load_image "$arg" ;;
    update) update_release "$arg" ;;
    init) initialize "$arg" ;;
    start) start ;;
    stop) managed; docker stop -t 90 "$NAME" ;;
    restart) managed; docker restart -t 90 "$NAME" >/dev/null; wait_ready ;;
    status) managed; docker ps -a --filter "name=^/${NAME}$"; docker inspect --format 'status={{.State.Status}} health={{if .State.Health}}{{.State.Health.Status}}{{end}} image={{.Image}}' "$NAME"; if [[ $(docker inspect -f '{{.State.Running}}' "$NAME") == true ]]; then docker stats --no-stream "$NAME"; fi ;;
    logs) managed; if [[ $arg == --follow ]]; then docker logs --tail 100 -f "$NAME"; else [[ ${arg:-100} =~ ^[1-9][0-9]*$ ]] || die '日志行数必须是正整数。'; docker logs --tail "${arg:-100}" "$NAME"; fi ;;
    doctor) doctor ;;
    backup) backup ;;
    *) help_text; die "未知命令：$command" ;;
  esac
}
if [[ ${BASH_SOURCE[0]} == "$0" ]]; then main "$@"; fi
