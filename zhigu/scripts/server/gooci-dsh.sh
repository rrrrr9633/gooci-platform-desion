#!/usr/bin/env bash
# Offline deployment manager. Bash 4.2 / systemd 219 command syntax is supported;
# this does NOT make the bundled Node 24 runtime compatible with CentOS 7.
set -Eeuo pipefail
umask 077

BASE=/gooci-dsh
SERVICE=gooci-dsh.service
ACCOUNT=gooci-dsh
UNIT=/etc/systemd/system/gooci-dsh.service
BWRAP=/usr/bin/bwrap
STAGE=
SNAPSHOT=
RECOVER=0
WAS_ACTIVE=0
MUTATED=0
PYTHON=

paths() {
  CONFIG="$BASE/dsh.env"
  DATA="$BASE/data"
  BACKUPS="$BASE/backups"
  RELEASE="$BASE/gooci-dsh-linux-$ARCH"
}
say() { printf '%s\n' "$*"; }
die() { say "错误：$*" >&2; exit 1; }
need_root() { [[ $EUID == 0 ]] || die '请使用 sudo bash /gooci-dsh/gooci-dsh.sh …'; }
version_ge() {
  awk -v actual="$1" -v minimum="$2" 'BEGIN {
    split(actual,a,"."); split(minimum,b,".");
    for(i=1;i<=4;i++){if(a[i]+0>b[i]+0)exit 0;if(a[i]+0<b[i]+0)exit 1} exit 0
  }'
}
detect_arch() {
  case "$(uname -m)" in
    x86_64) ARCH=x64 ;; aarch64) ARCH=arm64 ;;
    *) die '当前包仅支持 Linux x64 / arm64。' ;;
  esac
  paths
}
host_check() {
  local failed=0 libc kernel version command_name
  say "系统：$(cat /etc/centos-release 2>/dev/null || uname -s)"
  [[ $(uname -s) == Linux ]] || { say '不满足：必须在 Linux 上运行。'; failed=1; }
  kernel=$(uname -r)
  libc=$(getconf GNU_LIBC_VERSION 2>/dev/null | awk '{print $NF}') || libc=unknown
  say "架构：$(uname -m)；内核：$kernel；glibc：$libc"
  if [[ ! $libc =~ ^[0-9]+\.[0-9]+ ]] || ! version_ge "$libc" 2.28; then
    say '不满足：当前 Node 24 官方包要求 glibc >= 2.28；标准 CentOS 7.9 的 glibc 2.17 无法加载它。'
    failed=1
  fi
  if ! version_ge "${kernel%%-*}" 4.18; then
    say '不满足：本脚本按 Node 24 官方 Linux 支持基线要求内核 >= 4.18。'
    failed=1
  fi
  if [[ -x $BWRAP ]]; then
    version=$($BWRAP --version | awk '{print $NF}')
    say "Bubblewrap：$version"
    version_ge "$version" 0.8 || { say '不满足：需要 Bubblewrap >= 0.8。'; failed=1; }
  else
    say "不满足：缺少 $BWRAP（需要 Bubblewrap >= 0.8）。"
    failed=1
  fi
  for command_name in systemctl runuser tar sha256sum curl flock getent useradd groupadd install cp mv df du; do
    command -v "$command_name" >/dev/null || { say "缺少系统命令：$command_name"; failed=1; }
  done
  [[ -d /run/systemd/system ]] || { say '不满足：系统未以 systemd 启动。'; failed=1; }
  if (( failed )); then
    say '检查未通过。未停止服务、未替换程序、未修改系统库或安全策略。'
    say '请使用满足基线的系统；保留 CentOS 7 时需要另行制作和验证兼容运行环境。'
    return 1
  fi
  say '系统基线通过；部署时还会实际加载包内 Node、原生模块并检查命名空间。'
}
select_python() {
  local candidate
  for candidate in python3 python2 python; do
    if command -v "$candidate" >/dev/null && "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (2,7) else 1)' 2>/dev/null; then
      PYTHON=$candidate; return
    fi
  done
  die '归档校验需要系统 Python 2.7 或 Python 3（仅使用标准库）。'
}
real_directory() {
  [[ -d $1 && ! -L $1 && $(readlink -f -- "$1") == "$1" ]] || die "必须是实际目录，不能经过符号链接：$1"
}
lock() {
  [[ ! -L $BASE ]] || die "$BASE 不能是符号链接。"
  install -d -m 755 "$BASE"
  real_directory "$BASE"
  [[ $(stat -c %u "$BASE") == 0 ]] || die "$BASE 必须归 root 所有。"
  [[ ! -L $BASE/.operations.lock ]] || die '运维锁不能是符号链接。'
  exec 9>"$BASE/.operations.lock"
  flock -n 9 || die '已有部署或运维命令正在执行。'
}
managed() {
  [[ -f $UNIT && ! -L $UNIT ]] && grep -q '^# Managed by gooci-dsh.sh$' "$UNIT" || die "未初始化或服务不是本脚本管理的：$UNIT"
  [[ -f $CONFIG && ! -L $CONFIG ]] || die "缺少配置：$CONFIG"
  real_directory "$DATA"
  getent passwd "$ACCOUNT" >/dev/null || die "缺少服务账号：$ACCOUNT"
}
as_service() {
  runuser -u "$ACCOUNT" -- env -i PATH=/usr/bin:/bin LANG=C.UTF-8 \
    HOME="$BASE/service-home" USER="$ACCOUNT" LOGNAME="$ACCOUNT" "$@"
}
write_unit() {
  cat >"$UNIT" <<EOF
# Managed by gooci-dsh.sh
[Unit]
Description=Gooci DSH portable service
Wants=network-online.target
After=network-online.target

[Service]
Type=simple
User=$ACCOUNT
Group=$ACCOUNT
WorkingDirectory=$BASE
Environment=DSH_ENV_FILE=$CONFIG
Environment=HOME=$BASE/service-home
ExecStart=$RELEASE/bin/start
Restart=on-failure
RestartSec=5
TimeoutStopSec=90
KillMode=control-group
MemoryAccounting=true
UMask=0077

[Install]
WantedBy=multi-user.target
EOF
  chmod 644 "$UNIT"
  systemctl daemon-reload
}
initialize() {
  local origin=${1:-} port password home host
  [[ $origin =~ ^http://[a-zA-Z0-9.-]+:([0-9]+)$ ]] || die '用法：init http://服务器IP:3081（HTTP，显式指定端口，无路径）。'
  port=${BASH_REMATCH[1]}
  [[ ${#port} -le 5 ]] && (( 10#$port >= 1024 && 10#$port <= 65535 )) || die '端口需要在 1024–65535 之间。'
  port=$((10#$port))
  host=${origin#http://}
  host=${host%:*}
  host_check || return 1
  lock
  [[ ! -e $UNIT && ! -L $UNIT ]] || die "服务文件已存在，请保留现有配置，不要重复 init：$UNIT"
  [[ ! -e $CONFIG && ! -L $CONFIG && ! -e $DATA && ! -L $DATA ]] || die '发现已有配置/数据，拒绝初始化覆盖；迁移旧安装需要单独处理。'
  if getent passwd "$ACCOUNT" >/dev/null; then
    home=$(getent passwd "$ACCOUNT" | cut -d: -f6)
    [[ $home == "$BASE/service-home" && $(id -u "$ACCOUNT") != 0 ]] || die '同名账号已存在且不属于本部署。'
    [[ $(id -gn "$ACCOUNT") == "$ACCOUNT" ]] || die '现有服务账号的主组不匹配。'
  else
    getent group "$ACCOUNT" >/dev/null || groupadd --system "$ACCOUNT"
    useradd --system --gid "$ACCOUNT" --home-dir "$BASE/service-home" --shell /sbin/nologin "$ACCOUNT"
  fi
  install -d -m 700 -o "$ACCOUNT" -g "$ACCOUNT" "$DATA" "$BASE/service-home"
  install -d -m 700 "$BACKUPS" "$BASE/failures"
  install -d -m 755 "$BASE/incoming"
  password=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
  cat >"$CONFIG" <<EOF
DSH_HOME=$DATA
DSH_HOST=$host
DSH_PORT=$port
GOOCI_PUBLIC_ORIGIN=$origin
GOOCI_ADMIN_USERNAME=admin
GOOCI_ADMIN_PASSWORD='$password'
EOF
  chown "$ACCOUNT:$ACCOUNT" "$CONFIG"
  chmod 600 "$CONFIG"
  write_unit
  say "初始化完成。管理员初始密码只保存在 $CONFIG，可用 sudoedit 查看或修改。"
  say "上传部署包和 .sha256 到 $BASE/incoming，再执行 deploy。尚未启动服务。"
}

# Validate every member before extraction; preserve only in-tree relative links.
# Python 2.7 compatibility allows this check to run on an unchanged CentOS 7 host.
archive_check() {
  "$PYTHON" - "$1" "$2" "gooci-dsh-linux-$ARCH" <<'PY'
from __future__ import print_function
import hashlib, posixpath, re, sys, tarfile
archive, checksum, root = sys.argv[1:]
with open(checksum) as f:
    lines = [line.strip() for line in f if line.strip()]
if len(lines) != 1 or not re.match(r'^[a-fA-F0-9]{64}(\s|$)', lines[0]):
    sys.exit('Invalid SHA-256 file: expected exactly one hash')
h = hashlib.sha256()
with open(archive, 'rb') as f:
    for chunk in iter(lambda: f.read(1024 * 1024), b''):
        h.update(chunk)
if h.hexdigest().lower() != lines[0].split()[0].lower():
    sys.exit('SHA-256 mismatch; refusing deployment')
with tarfile.open(archive, 'r:gz') as tar:
    members = tar.getmembers()
    names, links = set(), set()
    for m in members:
        name = m.name.rstrip('/')
        if (not name or name in names or '\\' in name or any(ord(c) < 32 for c in name)
                or name.startswith('/') or '..' in name.split('/')
                or not (name == root or name.startswith(root + '/'))
                or name != posixpath.normpath(name)):
            sys.exit('Unsafe/duplicate archive path: ' + repr(name))
        if not (m.isdir() or m.isfile() or m.issym()) or m.mode & 0o7000:
            sys.exit('Unsupported archive entry: ' + repr(name))
        names.add(name)
        if m.issym():
            target = posixpath.normpath(posixpath.join(posixpath.dirname(name), m.linkname))
            if (posixpath.isabs(m.linkname) or '\\' in m.linkname
                    or any(ord(c) < 32 for c in m.linkname)
                    or not target.startswith(root + '/')):
                sys.exit('Link escapes release: ' + repr(name))
            links.add(name)
    for name in names:
        parent = posixpath.dirname(name)
        while parent:
            if parent in links:
                sys.exit('Archive writes through a symlink: ' + repr(name))
            parent = posixpath.dirname(parent)
    for required in ('runtime/bin/node', 'bin/start', 'bin/check', 'manifest.json'):
        if root + '/' + required not in names or root + '/' + required in links:
            sys.exit('Missing regular runtime entry: ' + required)
print('SHA-256 and archive paths OK')
PY
}
prepare_package() {
  local archive=$1
  [[ -f $archive && ! -L $archive && -f $archive.sha256 && ! -L $archive.sha256 ]] || die '请同时上传可信部署包和同名 .sha256 文件。'
  select_python
  STAGE=$(mktemp -d "$BASE/.stage-XXXXXXXX")
  chmod 755 "$STAGE"
  cp -- "$archive" "$STAGE/package.tar.gz"
  cp -- "$archive.sha256" "$STAGE/package.tar.gz.sha256"
  archive_check "$STAGE/package.tar.gz" "$STAGE/package.tar.gz.sha256"
  chmod 644 "$STAGE/package.tar.gz"
  install -d -m 755 -o "$ACCOUNT" -g "$ACCOUNT" "$STAGE/extracted"
  as_service tar -xzf "$STAGE/package.tar.gz" -C "$STAGE/extracted" --no-same-owner --no-same-permissions
  # Executability and ABI are tested as the service user before stopping the old service.
  as_service "$STAGE/extracted/gooci-dsh-linux-$ARCH/runtime/bin/node" --version
  config_url "$STAGE/extracted/gooci-dsh-linux-$ARCH" >/dev/null
}
config_url() {
  as_service "$1/runtime/bin/node" --env-file="$CONFIG" --input-type=module -e '
    import { readFileSync } from "node:fs";
    const expected = process.argv[1], arch = process.argv[2];
    const manifest = JSON.parse(readFileSync(process.argv[3]));
    const e = process.env, port = Number(e.DSH_PORT);
    if (manifest.target?.platform !== "linux" || manifest.target?.arch !== arch ||
        e.DSH_HOME !== expected || !Number.isInteger(port) || port < 1024 || port > 65535)
      throw new Error("部署平台、DSH_HOME 或 DSH_PORT 不匹配");
    const origin = new URL(e.GOOCI_PUBLIC_ORIGIN);
    if (!["http:", "https:"].includes(origin.protocol) || origin.origin !== e.GOOCI_PUBLIC_ORIGIN)
      throw new Error("GOOCI_PUBLIC_ORIGIN 必须是精确 HTTP(S) 来源，无路径");
    let host = e.DSH_HOST || "127.0.0.1";
    if (host === "0.0.0.0") host = "127.0.0.1";
    if (host === "::") host = "::1";
    if (host.includes(":")) host = `[${host}]`;
    console.log(new URL(`http://${host}:${port}/auth/login-tenants`).href);
  ' "$DATA" "$ARCH" "$1/manifest.json"
}
health() {
  local url public_host attempts=${1:-60} consecutive=0 i
  url=$(config_url "$RELEASE") || return 1
  public_host=$(as_service "$RELEASE/runtime/bin/node" --env-file="$CONFIG" -e 'console.log(new URL(process.env.GOOCI_PUBLIC_ORIGIN).host)') || return 1
  for ((i=0; i<attempts; i++)); do
    if systemctl is-active --quiet "$SERVICE" && curl --noproxy '*' -fsS --max-time 2 -H "Host: $public_host" "$url" >/dev/null; then
      consecutive=$((consecutive + 1))
      (( consecutive < 3 )) || { say '服务连续三次 HTTP 检查通过。'; return 0; }
    else
      consecutive=0
    fi
    sleep 1
  done
  say "健康检查失败，请执行 logs 查看原因。" >&2
  return 1
}
snapshot() {
  local id available needed
  id="$(date +%Y%m%d-%H%M%S)-$$"
  install -d -m 700 "$BACKUPS"
  needed=$(du -sk "$DATA" "$CONFIG" "$RELEASE" 2>/dev/null | awk '{n+=$1} END{print n+102400}') || true
  available=$(df -Pk "$BASE" | awk 'NR==2 {print $4}')
  (( available > needed )) || die '磁盘空间不足以备份完整程序和数据。'
  local target="$BACKUPS/$id"
  mkdir -m 700 "$target"
  cp -a -- "$DATA" "$CONFIG" "$target/"
  if [[ -d $RELEASE ]]; then cp -a -- "$RELEASE" "$target/"; fi
  cp -a -- "$UNIT" "$target/service.unit"
  printf '%s\n' "$WAS_ACTIVE" >"$target/was-active"
  if systemctl is-enabled --quiet "$SERVICE"; then printf '1\n'; else printf '0\n'; fi >"$target/was-enabled"
  printf '%s\n' "$BASE" >"$target/base"
  touch "$target/COMPLETE"
  SNAPSHOT=$target
  say "完整停服备份：$target"
}
stop_for_change() {
  if systemctl is-active --quiet "$SERVICE"; then WAS_ACTIVE=1; else WAS_ACTIVE=0; fi
  RECOVER=1
  systemctl stop "$SERVICE"
  if systemctl is-active --quiet "$SERVICE"; then die '服务未停止，拒绝复制活动数据库。'; fi
}
restore_snapshot() {
  local source=$1 failed
  [[ -f $source/COMPLETE && $(cat "$source/base") == "$BASE" ]] || return 1
  systemctl stop "$SERVICE" || return 1
  failed=$(mktemp -d "$BASE/failures/restore-XXXXXXXX") || return 1
  # Retain the replaced state for inspection, including any writes after the snapshot.
  local path
  for path in "$RELEASE" "$DATA" "$CONFIG"; do
    if [[ -e $path ]]; then mv -- "$path" "$failed/" || return 1; fi
  done
  cp -a -- "$source/data" "$source/dsh.env" "$BASE/" || return 1
  if [[ -d $source/gooci-dsh-linux-$ARCH ]]; then
    cp -a -- "$source/gooci-dsh-linux-$ARCH" "$BASE/" || return 1
  fi
  cp -a -- "$source/service.unit" "$UNIT" || return 1
  systemctl daemon-reload || return 1
  if [[ $(cat "$source/was-enabled") == 1 ]]; then
    systemctl enable "$SERVICE" || return 1
  else
    systemctl disable "$SERVICE" || return 1
  fi
  say "已恢复程序、配置和完整数据。被替换的状态保留在 $failed"
}
finish() {
  local code=$?
  trap - EXIT INT TERM
  set +e
  if (( code != 0 && RECOVER )); then
    say '操作失败，正在恢复操作前的状态……' >&2
    if (( MUTATED )); then
      if ! restore_snapshot "$SNAPSHOT"; then
        say "自动恢复未完成；保留 $BASE/.transaction 和备份，请先排查磁盘/权限。" >&2
        exit "$code"
      fi
    fi
    if (( WAS_ACTIVE )); then
      systemctl reset-failed "$SERVICE"
      if ! systemctl start "$SERVICE" || ! health 15; then
        say "旧状态已保留，但服务恢复失败，请检查日志。备份：$SNAPSHOT" >&2
        exit "$code"
      fi
    fi
    rm -f -- "$BASE/.transaction"
  fi
  if [[ -n $STAGE && $STAGE == "$BASE"/.stage-* ]]; then rm -rf -- "$STAGE"; fi
  exit "$code"
}
deploy() {
  host_check || return 1
  lock
  managed
  [[ ! -e $BASE/.transaction ]] || die "发现中断的事务，请先检查 $BASE/.transaction 并按文档恢复。"
  [[ ! -L $RELEASE ]] || die '程序路径不能是符号链接。'
  prepare_package "$1"
  stop_for_change
  snapshot
  printf '%s\n' "$SNAPSHOT" >"$BASE/.transaction"
  MUTATED=1
  if [[ -d $RELEASE ]]; then mv -- "$RELEASE" "$STAGE/previous"; fi
  mv -- "$STAGE/extracted/gooci-dsh-linux-$ARCH" "$RELEASE"
  # Check at the final fixed path (AppArmor may match this exact Node path).
  as_service "$RELEASE/bin/check"
  systemctl reset-failed "$SERVICE"
  systemctl start "$SERVICE"
  health
  systemctl enable "$SERVICE"
  rm -f -- "$BASE/.transaction"
  RECOVER=0
  say "部署成功。程序：$RELEASE；数据：$DATA；备份：$SNAPSHOT"
}
backup() {
  lock; managed
  [[ ! -e $BASE/.transaction ]] || die '存在中断的事务，请先恢复。'
  stop_for_change
  snapshot
  if (( WAS_ACTIVE )); then systemctl start "$SERVICE"; health; fi
  RECOVER=0
}
rollback() {
  local id=${1:-} confirmation=${2:-} source
  [[ $id =~ ^[0-9]{8}-[0-9]{6}-[0-9]+$ && $confirmation == --restore-data ]] || die '用法：rollback 备份ID --restore-data；会恢复该备份的完整数据。'
  source="$BACKUPS/$id"
  host_check || return 1
  lock; managed
  [[ ! -e $BASE/.transaction ]] || die '存在中断的事务，请先执行 recover。'
  [[ -f $source/COMPLETE && -d $source/gooci-dsh-linux-$ARCH && $(cat "$source/base") == "$BASE" ]] || die '不是包含程序和数据的完整备份。'
  stop_for_change
  snapshot
  printf '%s\n' "$SNAPSHOT" >"$BASE/.transaction"
  MUTATED=1
  restore_snapshot "$source"
  as_service "$RELEASE/bin/check"
  systemctl reset-failed "$SERVICE"
  systemctl start "$SERVICE"
  health
  rm -f -- "$BASE/.transaction"
  RECOVER=0
  say "回滚成功：$id。回滚前的完整状态保存在 $SNAPSHOT"
}
recover() {
  local source id
  host_check || return 1
  lock
  [[ -f $BASE/.transaction && ! -L $BASE/.transaction ]] || die '没有待恢复的事务。'
  source=$(cat "$BASE/.transaction")
  id=${source##*/}
  [[ $id =~ ^[0-9]{8}-[0-9]{6}-[0-9]+$ && $source == "$BACKUPS/$id" ]] || die '事务记录路径异常，请人工检查。'
  [[ -f $source/COMPLETE ]] || die '事务记录的备份不完整，请人工检查。'
  # The interrupted state may lack data/config, so do not require managed() here.
  restore_snapshot "$source"
  if [[ -d $RELEASE ]]; then as_service "$RELEASE/bin/check"; fi
  if [[ $(cat "$source/was-active") == 1 ]]; then
    systemctl reset-failed "$SERVICE"
    systemctl start "$SERVICE"
    health
  fi
  rm -f -- "$BASE/.transaction"
  say "中断事务已恢复：$source"
}
help_text() {
  cat <<'EOF'
用法：sudo bash /gooci-dsh/gooci-dsh.sh <命令>
  check                           只检查系统兼容性；已安装时再做包内检查
  init http://服务器IP:3081        创建账号、目录、配置、systemd 服务，不启动
  deploy /路径/部署包.tar.gz       安装/更新；要求同名 .sha256，失败恢复旧状态
  start | stop | restart          管理服务
  status                         服务状态、主进程内存、目录磁盘用量
  logs [行数]                    查看日志，默认 100 行
  logs --follow                  持续跟踪日志，Ctrl+C 退出
  backup                         停服备份完整程序、配置、数据，再恢复原运行状态
  backups                        列出完整备份 ID
  rollback ID --restore-data      程序与数据一起回滚，会恢复到备份时刻
  recover                        断电/强制终止后，恢复 .transaction 指向的备份

当前包不支持标准 CentOS 7.9（glibc 2.17 / 内核 3.10）。
脚本不下载部署包，不安装 Node/npm，不编译，不自动修改系统库、SELinux、防火墙。
EOF
}
main() {
  local command=${1:-help} arg=${2:-} pid
  case "$command" in help|-h|--help) help_text; return ;; esac
  need_root
  detect_arch
  trap finish EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  case "$command" in
    check)
      host_check
      if [[ -x $RELEASE/bin/check ]]; then managed; as_service "$RELEASE/bin/check"; fi ;;
    init) initialize "$arg" ;;
    deploy) [[ -n $arg ]] || die 'deploy 需要指定上传的 .tar.gz 文件。'; deploy "$arg" ;;
    start|restart)
      host_check; lock; managed
      [[ ! -e $BASE/.transaction ]] || die '存在中断的事务，请先恢复。'
      as_service "$RELEASE/bin/check"
      systemctl "$command" "$SERVICE"; health ;;
    stop) lock; managed; systemctl stop "$SERVICE" ;;
    status)
      systemctl status "$SERVICE" --no-pager --lines=0 || true
      systemctl show "$SERVICE" -p MainPID -p MemoryCurrent -p ActiveState
      pid=$(systemctl show "$SERVICE" -p MainPID | cut -d= -f2)
      if [[ $pid =~ ^[1-9][0-9]*$ ]]; then ps -p "$pid" -o pid,rss,%mem,etime,comm; fi
      du -sh "$RELEASE" "$DATA" "$BACKUPS" 2>/dev/null || true ;;
    logs)
      if [[ $arg == --follow ]]; then journalctl -u "$SERVICE" -n 100 -f;
      else [[ ${arg:-100} =~ ^[1-9][0-9]*$ ]] || die '日志行数必须是正整数。'; journalctl -u "$SERVICE" -n "${arg:-100}" --no-pager; fi ;;
    backup) backup ;;
    backups) if [[ -d $BACKUPS ]]; then find "$BACKUPS" -mindepth 2 -maxdepth 2 -name COMPLETE -printf '%h\n' | sed 's|.*/||' | sort; fi ;;
    rollback) rollback "$arg" "${3:-}" ;;
    recover) recover ;;
    *) help_text; die "未知命令：$command" ;;
  esac
}
if [[ ${BASH_SOURCE[0]} == "$0" ]]; then main "$@"; fi
