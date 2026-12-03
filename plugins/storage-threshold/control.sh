#!/system/bin/sh
# 存储警告阈值 control.sh（app-v1）。
# 修改 sys_storage_threshold_percentage / sys_storage_threshold_max_bytes 并向 SystemUI Hook
# 发布 owornate_storage_threshold_policy；所有算术均以 KiB 为单位，避免 32 位 mksh 整数溢出。
set -uf
data=${OW_PLUGIN_DATA:?}
config=${OW_PLUGIN_CONFIG:?}
POLICY_KEY=owornate_storage_threshold_policy
PCT_KEY=sys_storage_threshold_percentage
MAX_KEY=sys_storage_threshold_max_bytes
SYSTEMUI=com.heytap.wearable.systemui
RECEIPT=/data/user_de/0/com.heytap.wearable.systemui/files/owornate-storage-threshold.json
intent="$data/enabled"
orig_file="$data/original.env"
DEFAULT_TOTAL_KIB=3998380

receipt() {
  if [ -f "$intent" ]; then echo 'OWORNATE_PLUGIN_V1 enabled'; else echo 'OWORNATE_PLUGIN_V1 disabled'; fi
}
die() { echo "$1"; exit "${2:-5}"; }
bad() { echo "配置无效：$1"; exit 4; }

value_of() {
  printf '%s' "$json" | sed -n -E 's/^.*[{,]"'"$1"'":(\[[^]]*\]|"[^"]*"|-?[0-9]+|true|false)([,}].*)?$/\1/p'
}

canonical() {
  local file=$1 keys k v rest
  if [ -f "$file" ]; then
    [ "$(wc -c <"$file")" -le 16384 ] || bad '超过 16KiB'
    json=$(tr -d '\r\n' <"$file")
  else
    json='{}'
  fi
  case "$json" in '{'*'}') ;; *) bad '不是 JSON 对象';; esac
  case "$json" in *' '*|*'	'*|*\\*) bad '含有空白或转义字符';; esac
  keys=$(printf '%s' "$json" | grep -o '"[A-Za-z0-9_]*":' | tr -d '":')
  for k in $keys; do
    case "$k" in schema|thresholdMb|suppressPopup) ;;
      *) bad "未知字段 $k";; esac
  done
  [ -z "$(printf '%s\n' $keys | LC_ALL=C sort | uniq -d)" ] || bad '字段重复'

  v=$(value_of schema)
  case "$v" in ''|1) ;; *) bad 'schema 必须为 1';; esac

  v=$(value_of thresholdMb)
  case "$v" in
    '') THRESHOLD_MB=20;;
    0|[1-9]|[1-9][0-9]|[1-4][0-9][0-9]|500) THRESHOLD_MB=$v;;
    *) bad 'thresholdMb 必须为 0 到 500 的整数';;
  esac

  v=$(value_of suppressPopup)
  case "$v" in
    '') SUPPRESS_POPUP=false;;
    true|false) SUPPRESS_POPUP=$v;;
    *) bad 'suppressPopup 必须是布尔值';;
  esac

  rest=$(printf '%s' "$json" | sed -E 's/"(schema|thresholdMb)":-?[0-9]+//g; s/"suppressPopup":(true|false)//g')
  [ -z "$(printf '%s' "$rest" | tr -d '{},')" ] || bad '格式无法识别'
}

read_data_stats() {
  local out bsize total_blk free_blk avail_blk df_line
  TOTAL_KIB=$DEFAULT_TOTAL_KIB
  FREE_KIB=0
  USABLE_KIB=0
  out=$(stat -f /data 2>/dev/null || true)
  bsize=$(printf '%s\n' "$out" | sed -n -E 's/.*Block [Ss]ize:[[:space:]]*([0-9]+).*/\1/p' | head -n 1)
  total_blk=$(printf '%s\n' "$out" | sed -n -E 's/.*Blocks:[[:space:]]*Total:[[:space:]]*([0-9]+).*/\1/p' | head -n 1)
  free_blk=$(printf '%s\n' "$out" | sed -n -E 's/.*Free:[[:space:]]*([0-9]+).*/\1/p' | head -n 1)
  avail_blk=$(printf '%s\n' "$out" | sed -n -E 's/.*Available:[[:space:]]*([0-9]+).*/\1/p' | head -n 1)
  if [ -n "$bsize" ] && [ -n "$total_blk" ] && [ -n "$avail_blk" ] && [ "$bsize" -ge 1024 ]; then
    local kb_per_blk=$((bsize / 1024))
    TOTAL_KIB=$((total_blk * kb_per_blk))
    USABLE_KIB=$((avail_blk * kb_per_blk))
    if [ -n "$free_blk" ]; then FREE_KIB=$((free_blk * kb_per_blk)); fi
    return 0
  fi
  df_line=$(df -k /data 2>/dev/null | tail -n 1 || true)
  set -- $df_line
  case "${2:-}" in
    ''|*[!0-9]*) ;;
    *)
      TOTAL_KIB=$2
      case "${4:-}" in ''|*[!0-9]*) ;; *) USABLE_KIB=$4; FREE_KIB=$4;; esac
      ;;
  esac
}

calc_fallback_pct() {
  local mb=$1 total_kib=$2 target_kib pct
  if [ "$mb" -le 0 ]; then
    echo 0
    return 0
  fi
  target_kib=$((mb * 1024))
  pct=$(((target_kib * 100 + total_kib - 1) / total_kib))
  if [ "$pct" -lt 1 ]; then pct=1; fi
  if [ "$pct" -gt 20 ]; then pct=20; fi
  echo "$pct"
}

save_original() {
  [ -f "$orig_file" ] && return 0
  local pct max
  pct=$(settings get global "$PCT_KEY" 2>/dev/null || true)
  max=$(settings get global "$MAX_KEY" 2>/dev/null || true)
  case "$pct" in ''|*[!0-9]*) pct=null;; esac
  case "$max" in ''|*[!0-9]*) max=null;; esac
  mkdir -p "$data" || die '无法创建数据目录' 3
  printf 'ORIG_PCT=%s\nORIG_MAX=%s\n' "$pct" "$max" >"$orig_file.new" &&
    mv -f "$orig_file.new" "$orig_file" || die '无法保存原始设置' 3
}

restore_original() {
  local pct=20 max=null line
  if [ -f "$orig_file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        ORIG_PCT=*) pct=${line#ORIG_PCT=};;
        ORIG_MAX=*) max=${line#ORIG_MAX=};;
      esac
    done <"$orig_file"
  fi
  case "$pct" in
    ''|null|*[!0-9]*) settings put global "$PCT_KEY" 20 >/dev/null 2>&1 || die '无法恢复百分比阈值' 3;;
    *) settings put global "$PCT_KEY" "$pct" >/dev/null 2>&1 || die '无法恢复百分比阈值' 3;;
  esac
  case "$max" in
    ''|null|*[!0-9]*) settings delete global "$MAX_KEY" >/dev/null 2>&1 || true;;
    *) settings put global "$MAX_KEY" "$max" >/dev/null 2>&1 || die '无法恢复字节阈值' 3;;
  esac
}

write_policy() {
  local enabled_flag=$1
  local payload='{"version":1,"enabled":'"$enabled_flag"',"thresholdMb":'"$THRESHOLD_MB"',"suppressPopup":'"$SUPPRESS_POPUP"'}'
  settings put system "$POLICY_KEY" "$payload" >/dev/null 2>&1 || die '无法写入系统策略' 3
}

apply_settings() {
  local pct target_bytes
  read_data_stats
  pct=$(calc_fallback_pct "$THRESHOLD_MB" "$TOTAL_KIB")
  target_bytes=$((THRESHOLD_MB * 1048576))
  write_policy true
  settings put global "$PCT_KEY" "$pct" >/dev/null 2>&1 || die '无法写入百分比阈值' 3
  settings put global "$MAX_KEY" "$target_bytes" >/dev/null 2>&1 || die '无法写入字节阈值' 3
}

pid_of() { set -- $(pidof "$1" 2>/dev/null); echo "${1:-}"; }

emit_state() {
  local enabled=false hook_live=false sp rec_raw rec_pid sys_pct sys_max
  local pct_kib max_kib eff_kib alloc_kib
  [ -f "$intent" ] && enabled=true
  read_data_stats
  sp=$(pid_of "$SYSTEMUI")
  if [ -n "$sp" ] && [ -r "$RECEIPT" ]; then
    rec_raw=$(cat "$RECEIPT" 2>/dev/null || true)
    rec_pid=$(printf '%s' "$rec_raw" | sed -n -E 's/.*"pid":(-?[0-9]+).*/\1/p')
    if [ "$rec_pid" = "$sp" ]; then
      hook_live=true
    fi
  fi
  sys_pct=$(settings get global "$PCT_KEY" 2>/dev/null || true)
  case "$sys_pct" in ''|*[!0-9]*) sys_pct=20;; esac
  sys_max=$(settings get global "$MAX_KEY" 2>/dev/null || true)
  case "$sys_max" in ''|*[!0-9]*) sys_max=524288000;; esac

  pct_kib=$((TOTAL_KIB * sys_pct / 100))
  max_kib=$((sys_max / 1024))
  if [ "$pct_kib" -lt "$max_kib" ]; then eff_kib=$pct_kib; else eff_kib=$max_kib; fi
  if [ "$USABLE_KIB" -gt "$eff_kib" ]; then alloc_kib=$((USABLE_KIB - eff_kib)); else alloc_kib=0; fi

  printf 'OWORNATE_APP_V1 {"enabled":%s,"hookLive":%s,"thresholdMb":%s,"suppressPopup":%s,"totalKib":%s,"usableKib":%s,"freeKib":%s,"effectiveLowKib":%s,"allocatableKib":%s,"sysPct":%s,"sysMaxBytes":%s}\n' \
    "$enabled" "$hook_live" "$THRESHOLD_MB" "$SUPPRESS_POPUP" \
    "$TOTAL_KIB" "$USABLE_KIB" "$FREE_KIB" "$eff_kib" "$alloc_kib" "$sys_pct" "$sys_max"
}

case "${1:-}" in
  status) receipt ;;
  enable)
    canonical "$config"
    save_original
    apply_settings
    : >"$intent" || die '无法写入启用标记' 3
    receipt ;;
  disable)
    canonical "$config" 2>/dev/null || { THRESHOLD_MB=20; SUPPRESS_POPUP=false; }
    write_policy false
    restore_original
    rm -f "$intent" || die '无法移除启用标记' 3
    receipt ;;
  configure)
    canonical "$config"
    if [ -f "$intent" ]; then
      apply_settings
    fi
    receipt ;;
  restore)
    if [ -f "$intent" ]; then
      canonical "$config"
      apply_settings
    fi
    receipt ;;
  uninstall)
    THRESHOLD_MB=20; SUPPRESS_POPUP=false
    restore_original
    settings delete system "$POLICY_KEY" >/dev/null 2>&1 || true
    rm -f "$intent" "$orig_file" "$RECEIPT" || true
    receipt ;;
  state)
    canonical "$config" 2>/dev/null || { THRESHOLD_MB=20; SUPPRESS_POPUP=false; }
    emit_state ;;
  *) echo "unsupported action: ${1:-}"; exit 2 ;;
esac
