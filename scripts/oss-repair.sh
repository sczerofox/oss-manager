#!/usr/bin/env bash
# =============================================================
# oss-manager 运维修复工具（Linux 交互菜单版）
#
# 启动：
#   sudo bash oss-repair.sh
#
# 可选环境变量：
#   OSS_DB=/home/lazy/oss-manager/data/oss.db   指定数据库路径
#   OSS_SERVICE=oss-manager                     systemd 服务名
#   NEW_HOST=8.138.188.40                       修改监听地址时的默认值
#
# -------------------------------------------------------------
# 如何新增一个修复功能（菜单会自动出现，不需要改菜单代码）：
#   1) 定义一个函数   repair_<key>() { ... }
#   2) 在 REPAIR_KEYS  末尾追加 "<key>"
#   3) 在 REPAIR_NAMES 末尾追加 "菜单里显示的名称"
#   示例：
#     repair_demo() { echo "hello"; }
#     REPAIR_KEYS+=("demo")
#     REPAIR_NAMES+=("示例修复功能")
# =============================================================
set -uo pipefail

DB_PATH="${OSS_DB:-/home/lazy/oss-manager/data/oss.db}"
SERVICE_NAME="${OSS_SERVICE:-oss-manager}"
DEFAULT_NEW_HOST="${NEW_HOST:-8.138.188.40}"

# ---------- 输出颜色（仅终端时启用） ----------
if [ -t 1 ]; then
  C_RESET=$'\033[0m'; C_RED=$'\033[31m'; C_GREEN=$'\033[32m'; C_YELLOW=$'\033[33m'; C_CYAN=$'\033[36m'
else
  C_RESET=""; C_RED=""; C_GREEN=""; C_YELLOW=""; C_CYAN=""
fi
info() { echo "${C_CYAN}[信息]${C_RESET} $*"; }
ok()   { echo "${C_GREEN}[成功]${C_RESET} $*"; }
warn() { echo "${C_YELLOW}[警告]${C_RESET} $*"; }
err()  { echo "${C_RED}[错误]${C_RESET} $*"; }

SUDO=""
if [ "$(id -u)" -ne 0 ]; then
  SUDO="sudo"
fi

# =============================================================
# 修复功能注册表（新增功能改这里）
# =============================================================
REPAIR_KEYS=("host" "restore_backup")
REPAIR_NAMES=(
  "修改监听地址 host（server_config.host）"
  "从备份恢复数据库（data/oss.db.bak.*）"
)

# =============================================================
# 服务停止 / 启动 与异常兜底
# =============================================================
SERVICE_STOPPED=0

stop_service_if_active() {
  if command -v systemctl >/dev/null 2>&1 && systemctl is-active --quiet "$SERVICE_NAME" 2>/dev/null; then
    echo "停止服务 ${SERVICE_NAME} ..."
    if $SUDO systemctl stop "$SERVICE_NAME"; then
      SERVICE_STOPPED=1
      return 0
    fi
    err "停止服务 ${SERVICE_NAME} 失败"
    return 1
  fi
  return 0
}

start_service_if_stopped() {
  if [ "${SERVICE_STOPPED:-0}" = "1" ]; then
    echo "启动服务 ${SERVICE_NAME} ..."
    if $SUDO systemctl start "$SERVICE_NAME"; then
      SERVICE_STOPPED=0
      sleep 2
      return 0
    fi
    err "systemctl start ${SERVICE_NAME} 失败"
    return 1
  fi
  return 0
}

on_exit() {
  if [ "${SERVICE_STOPPED:-0}" = "1" ]; then
    echo
    warn "脚本退出时检测到服务仍处于停止状态，自动拉起 ${SERVICE_NAME} ..."
    $SUDO systemctl start "$SERVICE_NAME" >/dev/null 2>&1 || true
  fi
}
trap on_exit EXIT

# =============================================================
# 数据库相关的公共函数
# =============================================================
db_table_ok() {
  [ -f "$DB_PATH" ] || return 1
  local n
  n="$(sqlite3 "$DB_PATH" "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='server_config';" 2>/dev/null)" || return 1
  [ "$n" = "1" ]
}

get_server_row() {
  sqlite3 -separator '|' "$DB_PATH" "SELECT enabled, host, port FROM server_config WHERE id = 1;" 2>/dev/null
}

check_db() {
  if ! command -v sqlite3 >/dev/null 2>&1; then
    err "未找到 sqlite3，请先安装：CentOS 执行 sudo yum install -y sqlite，Ubuntu/Debian 执行 sudo apt-get install -y sqlite3"
    return 1
  fi
  if [ ! -f "$DB_PATH" ]; then
    err "数据库文件不存在：$DB_PATH"
    warn "可用 OSS_DB=路径 指定，或在主菜单选择「切换数据库路径」"
    return 1
  fi
  if ! db_table_ok; then
    err "$DB_PATH 中没有 server_config 表，请确认这是 oss-manager 的 data/oss.db"
    return 1
  fi
  return 0
}

backup_db() {
  local backup="${DB_PATH}.bak.$(date +%Y%m%d%H%M%S)"
  if cp -a "$DB_PATH" "$backup"; then
    touch "$backup"
    echo "已备份：$backup"
    BACKUP_FILE="$backup"
    return 0
  fi
  err "备份失败：$DB_PATH"
  return 1
}

restore_from_backup_file() {
  local file="$1"
  if cp -a "$file" "$DB_PATH"; then
    touch "$DB_PATH"
    ok "已用备份恢复：$file"
    return 0
  fi
  err "恢复失败：$file"
  return 1
}

show_service_status() {
  local port="$1" host="$2"
  if command -v systemctl >/dev/null 2>&1; then
    echo "服务状态：$(systemctl is-active "$SERVICE_NAME" 2>/dev/null || true)"
  fi
  if command -v ss >/dev/null 2>&1; then
    echo "端口监听："
    ss -tlnp 2>/dev/null | grep ":${port} " || echo "（未看到 ${port} 端口监听）"
  fi
  if command -v curl >/dev/null 2>&1; then
    echo -n "存活探测 http://${host}:${port}/api/system/ping -> "
    if curl -fsS --max-time 3 "http://${host}:${port}/api/system/ping" 2>/dev/null; then
      echo
    else
      echo "失败（确认 ${host} 已配置在本机网卡上，且防火墙放行了 ${port} 端口）"
    fi
  fi
}

# =============================================================
# 修复功能 1：修改监听地址 host
# =============================================================
repair_host() {
  echo
  echo "========== 修改监听地址（server_config.host） =========="
  check_db || return 1

  local row enabled old_host old_port
  row="$(get_server_row)"
  if [ -z "$row" ]; then
    err "server_config 表里没有 id=1 的配置行（服务首次启动后才会写入）"
    return 1
  fi
  enabled="$(echo "$row" | cut -d'|' -f1)"
  old_host="$(echo "$row" | cut -d'|' -f2)"
  old_port="$(echo "$row" | cut -d'|' -f3)"
  echo "数据库：$DB_PATH"
  echo "当前配置：enabled=${enabled}  host=${old_host}  port=${old_port}"

  local input new_host
  read -r -p "请输入新的 host 地址 [回车默认 ${DEFAULT_NEW_HOST}]（输入 q 取消）: " input || return 1
  case "$input" in
    q|Q) echo "已取消"; return 0 ;;
    "") new_host="$DEFAULT_NEW_HOST" ;;
    *) new_host="$input" ;;
  esac

  case "$new_host" in
    *[[:space:]]*|*"'"*|*'"'*)
      err "host 不能包含空白、单引号或双引号：${new_host}"
      return 1 ;;
  esac

  if [ "$new_host" = "$old_host" ]; then
    info "host 已经是 ${new_host}，无需修改。"
    return 0
  fi

  local ans
  read -r -p "确认把 host 从 ${old_host} 改为 ${new_host}？[y/N] " ans || return 1
  case "$ans" in
    y|Y|yes|YES) ;;
    *) echo "已取消"; return 0 ;;
  esac

  stop_service_if_active || return 1
  backup_db || { start_service_if_stopped || true; return 1; }

  local changed
  changed="$(sqlite3 "$DB_PATH" "UPDATE server_config SET host = '${new_host}' WHERE id = 1; SELECT changes();" 2>/dev/null)" || changed=""
  if [ "$changed" != "1" ]; then
    err "UPDATE 影响了 ${changed:-0} 行（预期 1 行），用备份还原"
    restore_from_backup_file "$BACKUP_FILE"
    start_service_if_stopped || true
    return 1
  fi

  local after
  after="$(sqlite3 "$DB_PATH" "SELECT host FROM server_config WHERE id = 1;" 2>/dev/null)" || after=""
  if [ "$after" != "$new_host" ]; then
    err "校验失败：当前 host=${after:-（读取失败）}，用备份还原"
    restore_from_backup_file "$BACKUP_FILE"
    start_service_if_stopped || true
    return 1
  fi

  echo "修改后："
  sqlite3 -header -column "$DB_PATH" "SELECT id, enabled, host, port FROM server_config;" 2>/dev/null

  local was_stopped="$SERVICE_STOPPED"
  start_service_if_stopped || true

  if [ "$was_stopped" = "1" ]; then
    if systemctl is-active --quiet "$SERVICE_NAME" 2>/dev/null; then
      ok "服务 ${SERVICE_NAME} 已启动"
      show_service_status "$old_port" "$new_host"
      ok "完成：server_config.host 已改为 ${new_host}，备份文件：${BACKUP_FILE}"
    else
      err "服务 ${SERVICE_NAME} 启动失败（常见原因：${new_host} 不在本机网卡上）"
      warn "查看日志：journalctl -u ${SERVICE_NAME} -n 50 --no-pager"
      local rb
      read -r -p "是否回滚到原 host ${old_host} 并重启服务？[Y/n] " rb || rb="y"
      case "$rb" in
        n|N|no|NO)
          SERVICE_STOPPED=0
          warn "未回滚，请手工处理。备份文件：${BACKUP_FILE}"
          return 1 ;;
        *)
          restore_from_backup_file "$BACKUP_FILE"
          if $SUDO systemctl start "$SERVICE_NAME"; then
            sleep 2
            if systemctl is-active --quiet "$SERVICE_NAME" 2>/dev/null; then
              ok "已回滚到 ${old_host}，服务已恢复"
            else
              err "已回滚数据库，但服务仍未启动，请查看：journalctl -u ${SERVICE_NAME} -n 50 --no-pager"
            fi
          else
            err "已回滚数据库，但启动服务失败，请查看：journalctl -u ${SERVICE_NAME} -n 50 --no-pager"
          fi
          SERVICE_STOPPED=0
          return 1 ;;
      esac
    fi
  else
    warn "未检测到运行中的 systemd 服务 ${SERVICE_NAME}，请手动重启 oss-manager 使新 host 生效。"
    ok "完成：server_config.host 已改为 ${new_host}，备份文件：${BACKUP_FILE}"
  fi
  return 0
}

# =============================================================
# 修复功能 2：从备份恢复数据库
# =============================================================
repair_restore_backup() {
  echo
  echo "========== 从备份恢复数据库 =========="
  check_db || return 1

  local backups=() f
  while IFS= read -r f; do
    [ -n "$f" ] && backups+=("$f")
  done < <(ls -1 "${DB_PATH}".bak.* 2>/dev/null | sort -r)

  if [ "${#backups[@]}" -eq 0 ]; then
    warn "没有找到备份文件：${DB_PATH}.bak.*"
    return 0
  fi

  echo "可用备份（按时间从新到旧）："
  local i=1 base ts
  for f in "${backups[@]}"; do
    base="$(basename "$f")"
    ts="${base##*.bak.}"
    if [ "${#ts}" -ge 14 ]; then
      printf '  %d) %s  (%s-%s-%s %s:%s:%s)\n' "$i" "$base" "${ts:0:4}" "${ts:4:2}" "${ts:6:2}" "${ts:8:2}" "${ts:10:2}" "${ts:12:2}"
    else
      printf '  %d) %s\n' "$i" "$base"
    fi
    i=$((i+1))
  done
  echo "  0) 取消"

  local choice
  read -r -p "请选择要恢复的备份编号: " choice || return 1
  case "$choice" in
    0) echo "已取消"; return 0 ;;
    ''|*[!0-9]*) err "无效编号：$choice"; return 1 ;;
  esac
  if [ "$choice" -lt 1 ] || [ "$choice" -gt "${#backups[@]}" ]; then
    err "无效编号：$choice"
    return 1
  fi
  local chosen="${backups[$((choice-1))]}"

  local ans
  read -r -p "确认用 $(basename "$chosen") 覆盖当前数据库？（覆盖前会先自动备份当前库）[y/N] " ans || return 1
  case "$ans" in y|Y|yes|YES) ;; *) echo "已取消"; return 0 ;; esac

  stop_service_if_active || return 1
  backup_db || { start_service_if_stopped || true; return 1; }
  local before_restore_backup="$BACKUP_FILE"

  if ! cp -a "$chosen" "$DB_PATH"; then
    err "恢复失败：$chosen"
    start_service_if_stopped || true
    return 1
  fi
  touch "$DB_PATH"

  local integrity
  integrity="$(sqlite3 "$DB_PATH" "PRAGMA integrity_check;" 2>/dev/null | head -n 1)" || integrity=""
  if [ "$integrity" != "ok" ]; then
    err "备份文件校验失败（integrity_check=${integrity:-失败}），已还原恢复前的数据库"
    cp -a "$before_restore_backup" "$DB_PATH"
    touch "$DB_PATH"
    start_service_if_stopped || true
    return 1
  fi
  ok "已用备份恢复：$(basename "$chosen")（恢复前的当前库已备份为 $(basename "$before_restore_backup")）"

  echo "server_config 当前内容："
  sqlite3 -header -column "$DB_PATH" "SELECT id, enabled, host, port FROM server_config;" 2>/dev/null

  local was_stopped="$SERVICE_STOPPED"
  start_service_if_stopped || true
  if [ "$was_stopped" = "1" ]; then
    if systemctl is-active --quiet "$SERVICE_NAME" 2>/dev/null; then
      ok "服务 ${SERVICE_NAME} 已重新启动"
    else
      err "服务 ${SERVICE_NAME} 启动失败，请查看：journalctl -u ${SERVICE_NAME} -n 50 --no-pager"
    fi
  else
    warn "未检测到运行中的 systemd 服务 ${SERVICE_NAME}，请手动重启 oss-manager"
  fi
  return 0
}

# =============================================================
# 查看当前配置 / 切换数据库路径
# =============================================================
show_config() {
  echo
  echo "========== 当前配置 =========="
  check_db || return 0
  echo "数据库：$DB_PATH"
  echo "server_config 表："
  sqlite3 -header -column "$DB_PATH" "SELECT id, enabled, host, port FROM server_config;" 2>/dev/null || err "读取 server_config 失败"
  echo
  echo "config 表（当前上下文与常用配置）："
  sqlite3 -header -column "$DB_PATH" "SELECT current_user, current_bucket, current_project, max_upload_size, token_ttl_seconds FROM config WHERE id = 1;" 2>/dev/null || true
  return 0
}

switch_db_path() {
  echo
  echo "当前数据库：$DB_PATH"
  local p
  read -r -p "请输入 data/oss.db 的新路径（直接回车取消）: " p || return 0
  if [ -z "$p" ]; then
    echo "已取消"
    return 0
  fi
  if [ ! -f "$p" ]; then
    err "文件不存在：$p"
    return 1
  fi
  if ! sqlite3 "$p" "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='server_config';" 2>/dev/null | grep -qx '1'; then
    err "$p 中没有 server_config 表，请确认这是 oss-manager 的 data/oss.db"
    return 1
  fi
  DB_PATH="$p"
  ok "数据库路径已切换为：$DB_PATH"
  return 0
}

# =============================================================
# 菜单
# =============================================================
repair_menu() {
  while true; do
    echo
    echo "---------------- 修复功能 ----------------"
    local i=1 name
    for name in "${REPAIR_NAMES[@]}"; do
      printf '  %d) %s\n' "$i" "$name"
      i=$((i+1))
    done
    echo "  0) 返回主菜单"

    local choice
    read -r -p "请选择修复功能: " choice || exit 0
    case "$choice" in
      0) return 0 ;;
      ''|*[!0-9]*) warn "无效输入：${choice}"; continue ;;
    esac
    if [ "$choice" -lt 1 ] || [ "$choice" -gt "${#REPAIR_KEYS[@]}" ]; then
      warn "没有这个编号：${choice}"
      continue
    fi

    local key="${REPAIR_KEYS[$((choice-1))]}"
    if declare -F "repair_${key}" >/dev/null 2>&1; then
      "repair_${key}"
    else
      err "功能 repair_${key} 尚未实现（检查 REPAIR_KEYS 与函数名是否对应）"
    fi

    echo
    read -r -p "按回车返回修复菜单..." _ || exit 0
  done
}

main_menu() {
  while true; do
    echo
    echo "============================================================"
    echo "  oss-manager 运维修复工具"
    echo "  数据库：$DB_PATH"
    echo "  服务  ：${SERVICE_NAME}（systemd）"
    if db_table_ok; then
      local row
      row="$(get_server_row)"
      if [ -n "$row" ]; then
        echo "  配置  ：enabled=$(echo "$row" | cut -d'|' -f1)  host=$(echo "$row" | cut -d'|' -f2)  port=$(echo "$row" | cut -d'|' -f3)"
      else
        echo "  配置  ：（server_config 无 id=1 记录）"
      fi
    fi
    echo "============================================================"
    echo "  1) 修复（进入修复功能菜单）"
    echo "  2) 查看当前配置"
    echo "  3) 切换数据库路径"
    echo "  0) 退出"
    echo

    local choice
    read -r -p "请选择功能 [0-3]: " choice || exit 0
    case "$choice" in
      1) repair_menu ;;
      2) show_config; read -r -p "按回车返回主菜单..." _ || exit 0 ;;
      3) switch_db_path; read -r -p "按回车返回主菜单..." _ || exit 0 ;;
      0) echo "再见"; exit 0 ;;
      *) warn "无效输入：${choice}" ;;
    esac
  done
}

# =============================================================
# 启动检查
# =============================================================
init_check() {
  if ! command -v sqlite3 >/dev/null 2>&1; then
    err "未找到 sqlite3，请先安装：CentOS 执行 sudo yum install -y sqlite，Ubuntu/Debian 执行 sudo apt-get install -y sqlite3"
    exit 1
  fi
  if [ ! -f "$DB_PATH" ]; then
    warn "数据库文件不存在：$DB_PATH"
    if [ -n "${OSS_DB:-}" ]; then
      err "环境变量 OSS_DB 指定的路径无效，请检查"
      exit 1
    fi
    local p
    read -r -p "请输入 data/oss.db 的实际路径（输入 q 退出）: " p || exit 1
    case "$p" in
      q|Q|"") err "未指定有效的数据库路径"; exit 1 ;;
    esac
    if [ ! -f "$p" ]; then
      err "文件不存在：$p"
      exit 1
    fi
    DB_PATH="$p"
  fi
  if ! db_table_ok; then
    err "$DB_PATH 中没有 server_config 表，请确认这是 oss-manager 的 data/oss.db"
    exit 1
  fi
}

init_check
main_menu
