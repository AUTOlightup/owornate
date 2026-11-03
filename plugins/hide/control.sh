#!/system/bin/sh
# 一键隐藏 control.sh（app-v1）。只写本插件数据目录、固定公共目录 SHARED、两个 Hook 自己的
# 输出目录，以及 owornate_hide_state / owornate_hide_request 两个系统键。
# 不停止任何应用，不改变网络或 NFC 开关。通知清理由本插件的 SystemUI 组件处理。
set -uf
data=${OW_PLUGIN_DATA:?}
config=${OW_PLUGIN_CONFIG:?}
SHARED=/data/local/tmp/owornate-plugins/dev.owornate.hide
OUT=/data/user_de/0/com.heytap.wearable.launcher/files/owornate-hide
SOUT=/data/user_de/0/com.android.settings/files/owornate-hide
LEGACY=/data/local/tmp/watchhide
LAUNCHER=com.heytap.wearable.launcher
SETTINGS_APP=com.android.settings
STATE_KEY=owornate_hide_state
REQUEST_KEY=owornate_hide_request
PUBLIC_KEY=owornate_hide_public.dev.owornate.hide
CLEAR_REQUEST=owornate_hide_clear_request.dev.owornate.hide
CLEAR_RESULT=owornate_hide_clear_result.dev.owornate.hide
intent="$data/enabled"
ACK=

receipt() {
  if [ -f "$intent" ]; then echo 'OWORNATE_PLUGIN_V1 enabled'; else echo 'OWORNATE_PLUGIN_V1 disabled'; fi
}
die() { echo "$1"; exit "${2:-5}"; }
bool() { if [ "$1" = 1 ]; then echo true; else echo false; fi; }

# ---- configuration ---------------------------------------------------------------------------
# The manager stores configuration as one compact org.json line. Values here never contain
# quotes, backslashes or whitespace, so a flat pattern match is exact for this schema.
bad() { echo "配置无效：$1"; exit 4; }
value_of() {
  printf '%s' "$json" | sed -n -E 's/^.*[{,]"'"$1"'":(\[[^]]*\]|"[^"]*"|-?[0-9]+|true|false)([,}].*)?$/\1/p'
}
items() { printf '%s' "$1" | sed -E 's/^\[//; s/\]$//' | tr ',' '\n' | sed '/^$/d'; }
canonical() {
  local file=$1 keys k v apps tiles trigger gesture status settings clear rest n line body
  if [ -f "$file" ]; then
    [ "$(wc -c <"$file")" -le 65536 ] || bad '超过 64KiB'
    json=$(tr -d '\r\n' <"$file")
  else
    json='{}'
  fi
  case "$json" in '{'*'}') ;; *) bad '不是 JSON 对象';; esac
  case "$json" in *' '*|*'	'*|*\\*) bad '含有空白或转义字符';; esac
  keys=$(printf '%s' "$json" | grep -o '"[A-Za-z0-9_]*":' | tr -d '":')
  for k in $keys; do
    case "$k" in schema|apps|tiles|triggerTile|gesture|hideNetworkStatus|hideNetworkSettings|clearNotificationsOnHide) ;;
      *) bad "未知字段 $k";; esac
  done
  [ -z "$(printf '%s\n' $keys | LC_ALL=C sort | uniq -d)" ] || bad '字段重复'

  v=$(value_of schema)
  case "$v" in ''|1) ;; *) bad 'schema 必须为 1';; esac

  apps=
  v=$(value_of apps)
  case "$v" in ''|'[]') ;; '['*']')
    n=0
    for line in $(items "$v"); do
      printf '%s' "$line" | grep -Eq '^"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+"$' || bad "应用包名 $line"
      [ "${#line}" -le 257 ] || bad '应用包名过长'
      n=$((n + 1))
    done
    [ "$n" -le 512 ] || bad '应用超过 512 个'
    apps=$(items "$v" | LC_ALL=C sort -u | tr '\n' ',' | sed 's/,$//');;
  *) bad 'apps 必须是字符串数组';; esac

  tiles=
  v=$(value_of tiles)
  case "$v" in ''|'[]') ;; '['*']')
    n=0
    for line in $(items "$v"); do
      printf '%s' "$line" | grep -Eq '^[0-9]{1,5}$' || bad "格子标识 $line"
      n=$((n + 1))
    done
    [ "$n" -le 128 ] || bad '格子超过 128 个'
    tiles=$(items "$v" | sed -E 's/^0+([0-9])/\1/' | LC_ALL=C sort -n -u | tr '\n' ',' | sed 's/,$//');;
  *) bad 'tiles 必须是整数数组';; esac

  trigger=$(value_of triggerTile)
  case "$trigger" in '') trigger='"nfc"';; '"nfc"') ;; *)
    printf '%s' "$trigger" | grep -Eq '^[0-9]{1,5}$' || bad '快捷格子无效'
    trigger=$(printf '%s' "$trigger" | sed -E 's/^0+([0-9])/\1/')
    case ",$tiles," in *",$trigger,"*) bad '快捷格子不能同时作为隐藏格子';; esac;;
  esac

  gesture=$(value_of gesture)
  case "$gesture" in '') gesture=single;; '"single"'|'"double"'|'"triple"'|'"long"') gesture=$(printf '%s' "$gesture" | tr -d '"');;
    *) bad '手势必须是 single/double/triple/long';; esac
  status=$(value_of hideNetworkStatus)
  case "$status" in '') status=true;; true|false) ;; *) bad 'hideNetworkStatus 必须是布尔值';; esac
  settings=$(value_of hideNetworkSettings)
  case "$settings" in '') settings=true;; true|false) ;; *) bad 'hideNetworkSettings 必须是布尔值';; esac
  clear=$(value_of clearNotificationsOnHide)
  case "$clear" in '') clear=false;; true|false) ;; *) bad 'clearNotificationsOnHide 必须是布尔值';; esac

  # Everything except the recognized pairs must be structure only.
  rest=$(printf '%s' "$json" | sed -E 's/"(apps|tiles)":\[[^]]*\]//g; s/"(triggerTile|gesture)":("[^"]*"|[0-9]+)//g; s/"schema":-?[0-9]+//g; s/"(hideNetworkStatus|hideNetworkSettings|clearNotificationsOnHide)":(true|false)//g')
  [ -z "$(printf '%s' "$rest" | tr -d '{},')" ] || bad '格式无法识别'

  body='"apps":['"$apps"'],"tiles":['"$tiles"'],"triggerTile":'"$trigger"',"gesture":"'"$gesture"'","hideNetworkStatus":'"$status"',"hideNetworkSettings":'"$settings"',"clearNotificationsOnHide":'"$clear"
  REV=$(printf '%s' "$body" | sha256sum | cut -c1-12)
  CANON='{"schema":1,"rev":"'"$REV"'",'"$body"'}'
}
publish() {
  mkdir -p "$SHARED" || die '无法创建公共目录' 3
  chmod 755 "${SHARED%/*}" "$SHARED" || die '无法设置公共目录权限' 3
  printf '%s\n' "$CANON" >"$SHARED/config.json.new" && chmod 644 "$SHARED/config.json.new" &&
    mv -f "$SHARED/config.json.new" "$SHARED/config.json" || die '无法发布配置' 3
}
published_rev() { sed -n -E 's/.*"rev":"([0-9a-f]{12})".*/\1/p' "$SHARED/config.json" 2>/dev/null; }

# ---- live components -------------------------------------------------------------------------
pid_of() { set -- $(pidof "$1" 2>/dev/null); echo "${1:-}"; }
json_line() {
  local text
  [ -r "$1" ] || return 1
  text=$(cat "$1" 2>/dev/null) || return 1
  case "$text" in *'
'*) return 1;; "$2"*"$3") printf '%s' "$text";; *) return 1;; esac
}
live_number() { printf '%s' "$1" | sed -n -E 's/.*"'"$2"'":(-?[0-9]+).*/\1/p'; }
is_live() {
  local p text
  p=$(pid_of "$LAUNCHER")
  [ -n "$p" ] || return 1
  text=$(json_line "$OUT/live.json" '{' '}') || return 1
  [ "$(live_number "$text" pid)" = "$p" ]
}
request() {
  local current seq n line
  current=$(settings get system "$REQUEST_KEY" 2>/dev/null)
  n=0
  [ -r "$data/.request-seq" ] && IFS= read -r n <"$data/.request-seq"
  case "$n" in ''|*[!0-9]*) n=0;; esac
  n=$((n + 1)); seq=$(printf '%08x' "$n")
  case "$current" in "$seq:"*) n=$((n + 1)); seq=$(printf '%08x' "$n");; esac
  printf '%s\n' "$n" >"$data/.request-seq" || return 1
  settings put system "$REQUEST_KEY" "$seq:$1" >/dev/null 2>&1 || return 1
  n=0
  while [ "$n" -lt 40 ]; do
    if IFS= read -r line <"$OUT/ack" 2>/dev/null; then
      case "$line" in "$seq "*) ACK=$line; return 0;; esac
    fi
    sleep 0.2
    n=$((n + 1))
  done
  return 1
}
live_error() {
  json_line "$OUT/live.json" '{' '}' | sed -n -E 's/.*"error":"([^"]*)".*/\1/p' | tr -d '\\' | cut -c1-200
}
emit_state() {
  local persisted launcher settings sp running slive configured
  persisted=$(settings get system "$STATE_KEY" 2>/dev/null)
  case "$persisted" in 0|1) ;; *) persisted=null;; esac
  if is_live; then launcher=$(json_line "$OUT/live.json" '{' '}'); else launcher=null; fi
  sp=$(pid_of "$SETTINGS_APP")
  running=false; slive=null
  if [ -n "$sp" ]; then
    running=true
    slive=$(json_line "$SOUT/live.json" '{' '}') && [ "$(live_number "$slive" pid)" = "$sp" ] || slive=null
  fi
  configured=$(published_rev)
  printf 'OWORNATE_APP_V1 {"enabled":%s,"live":%s,"persisted":%s,"configRev":"%s","launcher":%s,"settings":{"running":%s,"live":%s}}\n' \
    "$( [ -f "$intent" ] && echo true || echo false )" "$( [ "$launcher" = null ] && echo false || echo true )" \
    "$persisted" "$configured" "$launcher" "$running" "$slive"
}
switch() {
  local wanted
  [ -f "$intent" ] || die '插件未启用'
  is_live || die '隐藏组件尚未就绪，请稍后重试'
  request "$1" || die '隐藏组件没有响应，状态未确认'
  set -- $ACK "$1"
  wanted=0; [ "$5" = hide ] && wanted=1
  case "$4" in
    ok) [ "$2" = "$wanted" ] || die '状态未确认';;
    partial) die "已切换，但部分内容未完成：$(live_error)";;
    *) die "操作失败：$(live_error)";;
  esac
  emit_state
}

# ---- previous WatchHide lists (migration import) ---------------------------------------------
legacy() {
  local f source= apps= tiles= line
  for f in "$LEGACY/hook-before-owornate-hide.js" "$LEGACY/hook-before-v14.js" "$LEGACY/hook.js"; do
    [ -r "$f" ] && grep -q 'const hiddenAppPackages = {' "$f" && { source=$f; break; }
  done
  if [ -n "$source" ]; then
    for line in $(sed -n '/const hiddenAppPackages = {/,/};/p' "$source" |
        sed -n -E "s/^[[:space:]]*'([A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+)':[[:space:]]*true.*/\1/p"); do
      apps="$apps${apps:+,}\"$line\""
    done
    for line in $(sed -n -E 's/.*const hiddenTiles = \{([^}]*)\}.*/\1/p' "$source" | tr ',' '\n' |
        sed -n -E 's/^[[:space:]]*([0-9]{1,5}):[[:space:]]*true.*/\1/p'); do
      tiles="$tiles${tiles:+,}$line"
    done
  fi
  printf 'OWORNATE_APP_V1 {"source":"%s","apps":[%s],"tiles":[%s]}\n' "$source" "$apps" "$tiles"
}

case "${1:-}" in
  status) receipt ;;
  enable)
    canonical "$config"
    publish
    # Enabling always starts in the shown state; the user hides explicitly.
    if is_live; then request show || die '隐藏组件没有确认显示状态'
    else settings put system "$STATE_KEY" 0 >/dev/null 2>&1 || die '无法写入状态' 3; fi
    settings put system "$PUBLIC_KEY" '{"version":1,"publisher":"dev.owornate.hide","state":"shown"}' >/dev/null 2>&1 || die '无法发布状态' 3
    : >"$intent" || exit 3
    receipt ;;
  disable)
    # Restore the display first; the manager then removes the resident components.
    if is_live; then request show || true; fi
    settings put system "$STATE_KEY" 0 >/dev/null 2>&1 || die '无法写入状态' 3
    settings put system "$PUBLIC_KEY" '{"version":1,"publisher":"dev.owornate.hide","state":"unavailable"}' >/dev/null 2>&1 || die '无法撤销公开状态' 3
    rm -f "$intent" || exit 3
    receipt ;;
  configure)
    canonical "$config"
    if [ -f "$intent" ]; then
      previous=
      [ -f "$SHARED/config.json" ] && previous=$(cat "$SHARED/config.json")
      publish
      if is_live; then
        if ! request reload || ! set -- $ACK || [ "$4" != ok ] || [ "$3" != "$REV" ]; then
          detail=$(live_error)
          if [ -n "$previous" ]; then
            printf '%s\n' "$previous" >"$SHARED/config.json.new" && chmod 644 "$SHARED/config.json.new" &&
              mv -f "$SHARED/config.json.new" "$SHARED/config.json"
            request reload || true
          fi
          die "隐藏组件没有确认新配置，已恢复原配置${detail:+：$detail}"
        fi
      fi
    fi
    receipt ;;
  uninstall)
    settings put system "$PUBLIC_KEY" '{"version":1,"publisher":"dev.owornate.hide","state":"unavailable"}' >/dev/null 2>&1 || die '无法撤销公开状态' 3
    rm -f "$intent" || exit 3
    settings put system "$STATE_KEY" 0 >/dev/null 2>&1 || true
    settings delete system "$REQUEST_KEY" >/dev/null 2>&1 || true
    settings delete system "$STATE_KEY" >/dev/null 2>&1 || true
    settings delete system "$CLEAR_REQUEST" >/dev/null 2>&1 || true
    settings delete system "$CLEAR_RESULT" >/dev/null 2>&1 || true
    rm -rf "$SHARED" "$OUT" "$SOUT"
    rmdir "${SHARED%/*}" 2>/dev/null || true
    receipt ;;
  hide|show) switch "$1" ;;
  state) emit_state ;;
  tiles)
    if is_live && tiles=$(json_line "$OUT/tiles.json" '[' ']'); then
      printf 'OWORNATE_APP_V1 {"live":true,"tiles":%s}\n' "$tiles"
    else
      printf 'OWORNATE_APP_V1 {"live":false,"tiles":[]}\n'
    fi ;;
  legacy) legacy ;;
  *) echo "unsupported action: ${1:-}"; exit 2 ;;
esac
