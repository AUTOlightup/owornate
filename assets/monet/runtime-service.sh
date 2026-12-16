#!/system/bin/sh
# Shared supervisor for the manager-owned features. Launcher identity is cached by PID + starttime.
# v5 also injects settings-hook.js and systemui-hook.js while an enabled module has the
# corresponding payload. Those processes are checked every second; the Launcher every five.
BASE=/data/local/tmp/watchworkshop-runtime
SELF=$BASE/runtime-service.sh
PKG=com.heytap.wearable.launcher
SETTINGS_PKG=com.android.settings
SMARK=/data/user_de/0/$SETTINGS_PKG/files/watchworkshop-settings.json
SYSTEMUI_PKG=com.heytap.wearable.systemui
UIMARK=/data/user_de/0/$SYSTEMUI_PKG/files/watchworkshop-systemui.json
FEATURES='monet widgets capture'
PIDFILE=$BASE/service.pid
STARTFILE=$BASE/service.start
LOCK=$BASE/service.lock
MARK=/data/user_de/0/$PKG/files/watchworkshop-runtime.json
INJECT=$BASE/frida-inject
SHIM=$BASE/java-bridge-shim.js
PROC_START=
has_feature() { case " $1 " in *" $2 "*) return 0;; esac; return 1; }
safe_id() {
  local id=$1 part rest
  [ ${#id} -le 80 ] || return 1
  case "$id" in ''|.*|*.|*..*|*[!a-z0-9._-]*) return 1;; esac
  case "$id" in *.*) ;; *) return 1;; esac
  rest=$id
  while :; do
    part=${rest%%.*}
    case "$part" in ''|[!a-z0-9]*|*[!a-z0-9]|*[!a-z0-9_-]*) return 1;; esac
    [ "$part" = "$rest" ] && break
    rest=${rest#*.}
  done
  return 0
}
third_id() {
  safe_id "$1" || return 1
  has_feature "$FEATURES" "$1" && return 1
  case "$1" in dev.owornate.monet|dev.owornate.widgets|dev.owornate.capture|monet.disabled|widgets.disabled|capture.disabled) return 1;; esac
  return 0
}
third_modules() {
  local p f
  for p in "$BASE"/modules/*; do
    [ -d "$p" ] || continue
    f=${p##*/}
    third_id "$f" && [ -f "$p/installed" ] && printf '%s\n' "$f"
  done | LC_ALL=C sort
}
read_start() {
  local line tail
  [ -r "/proc/$1/stat" ] || return 1
  IFS= read -r line <"/proc/$1/stat" || return 1
  tail=${line##*) }
  set -- $tail
  [ $# -ge 20 ] || return 1
  shift 19
  PROC_START=$1
}
cmdline() { tr '\0' ' ' <"/proc/$1/cmdline" 2>/dev/null; }
is_launcher() {
  set -- $(cmdline "$1")
  [ "$#" = 1 ] && [ "$1" = "$PKG" ]
}
launcher() {
  set -- $(pidof "$PKG" 2>/dev/null)
  TARGET=${1:-}
  case "$TARGET" in ''|*[!0-9]*) return 1;; esac
  is_launcher "$TARGET" && read_start "$TARGET"
}
is_settings() {
  set -- $(cmdline "$1")
  [ "$#" = 1 ] && [ "$1" = "$SETTINGS_PKG" ]
}
settings_app() {
  set -- $(pidof "$SETTINGS_PKG" 2>/dev/null)
  STARGET=${1:-}
  case "$STARGET" in ''|*[!0-9]*) return 1;; esac
  is_settings "$STARGET" && read_start "$STARGET"
}
is_systemui() {
  set -- $(cmdline "$1")
  [ "$#" = 1 ] && [ "$1" = "$SYSTEMUI_PKG" ]
}
systemui_app() {
  set -- $(pidof "$SYSTEMUI_PKG" 2>/dev/null)
  UTARGET=${1:-}
  case "$UTARGET" in ''|*[!0-9]*) return 1;; esac
  is_systemui "$UTARGET" && read_start "$UTARGET"
}
# Fixed at service start; every runtime change restarts the service.
settings_wanted() {
  local f
  [ -s "$BASE/settings-hook.js" ] || return 1
  for f in $(third_modules); do
    [ ! -f "$BASE/modules/$f/disabled" ] && [ -f "$BASE/payloads/$f/settings.js" ] && return 0
  done
  return 1
}
systemui_wanted() {
  local f
  [ -s "$BASE/systemui-hook.js" ] || return 1
  for f in $(third_modules); do
    [ ! -f "$BASE/modules/$f/disabled" ] && [ -f "$BASE/payloads/$f/systemui.js" ] && return 0
  done
  return 1
}
service_pid() {
  local p s
  [ -r "$PIDFILE" ] || return 1
  IFS= read -r p <"$PIDFILE"
  case "$p" in ''|*[!0-9]*) return 1;; esac
  [ "$(cmdline "$p")" = "sh $SELF run " ] || return 1
  IFS= read -r s <"$STARTFILE" || return 1
  read_start "$p" && [ "$s" = "$PROC_START" ] || return 1
  printf '%s\n' "$p"
}
any_enabled() {
  local f
  for f in $FEATURES; do
    [ -f "$BASE/modules/$f" ] && [ ! -f "$BASE/modules/$f.disabled" ] &&
      [ -f "$BASE/payloads/$f/hook.js" ] && return 0
  done
  for f in $(third_modules); do
    [ ! -f "$BASE/modules/$f/disabled" ] && payload_any "$f" && return 0
  done
  return 1
}
payload_any() {
  [ -f "$BASE/payloads/$1/hook.js" ] || [ -f "$BASE/payloads/$1/settings.js" ] ||
    [ -f "$BASE/payloads/$1/systemui.js" ]
}
ours() {
  local f value
  mapped "$1" || return 1
  [ -r "$MARK" ] && grep -q '"version":2' "$MARK" && grep -q '"pid":'"$1"'[,}]' "$MARK" && grep -q '"error":""' "$MARK" && grep -q '"extensions":{' "$MARK" || return 1
  for f in $FEATURES; do
    value=false
    if [ -f "$BASE/modules/$f" ] && [ ! -f "$BASE/modules/$f.disabled" ]; then value=true; fi
    grep -q '"'"$f"'":'"$value" "$MARK" || return 1
  done
  for f in $(third_modules); do
    [ -f "$BASE/payloads/$f/hook.js" ] || continue
    value=false
    [ -f "$BASE/modules/$f/disabled" ] || value=true
    grep -Fq '"'"$f"'":'"$value" "$MARK" || return 1
  done
}
ours_settings() {
  mapped "$1" || return 1
  [ -r "$SMARK" ] && grep -q '"version":1' "$SMARK" && grep -q '"pid":'"$1"'[,}]' "$SMARK" && grep -q '"error":""' "$SMARK"
}
ours_systemui() {
  local f value
  mapped "$1" || return 1
  [ -r "$UIMARK" ] && grep -q '"version":1' "$UIMARK" && grep -q '"pid":'"$1"'[,}]' "$UIMARK" && grep -q '"error":""' "$UIMARK" || return 1
  for f in $(third_modules); do
    [ -f "$BASE/payloads/$f/systemui.js" ] || continue
    value=false; [ -f "$BASE/modules/$f/disabled" ] || value=true
    grep -Fq '"'"$f"'":'"$value" "$UIMARK" || return 1
  done
}
mapped() { grep -q frida-agent-32.so "/proc/$1/maps" 2>/dev/null; }
log() {
  # Rotation happens only on events, no steady-state disk writes.
  [ ! -f "$BASE/service.log" ] || [ "$(wc -c <"$BASE/service.log")" -lt 65536 ] || mv "$BASE/service.log" "$BASE/service.log.old"
  printf '%s %s\n' "$(date '+%m-%d %H:%M:%S')" "$*" >>"$BASE/service.log"
}
selinux_patched() {
  [ -r /sys/fs/selinux/policy ] && [ -e /sys/fs/selinux/load ] &&
    grep -aq frida_memfd /sys/fs/selinux/policy 2>/dev/null &&
    grep -aq frida_file /sys/fs/selinux/policy 2>/dev/null
}
exec_inject() {
  local mode=$1; shift
  if [ -e /sys/fs/selinux/load ] && { [ "$mode" = version ] || selinux_patched; }; then
    if [ -x /vendor/bin/busybox ] && /vendor/bin/busybox unshare -m --propagation slave true 2>/dev/null; then
      exec /vendor/bin/busybox unshare -m --propagation slave /system/bin/sh -c \
        '/vendor/bin/busybox mount -o bind /dev/null /sys/fs/selinux/load 2>/dev/null; exec "$@"' _ "$INJECT" "$@"
    elif command -v unshare >/dev/null 2>&1 && unshare -m --propagation slave true 2>/dev/null; then
      exec unshare -m --propagation slave /system/bin/sh -c \
        'mount -o bind /dev/null /sys/fs/selinux/load 2>/dev/null; exec "$@"' _ "$INJECT" "$@"
    fi
  fi
  exec "$INJECT" "$@"
}
inject() {
  local p script check pre alive child n rc stat tail run_script staged=
  p=$1; script=${2:-$BASE/hook.js}; check=${3:-ours}; pre=${4:-}; alive=${5:-is_launcher}
  if mapped "$p"; then
    "$check" "$p" && return 0
    log "foreign Frida agent ${pre}pid=$p; refusing duplicate injection"
    return 1
  fi
  run_script=$script
  if [ -s "$SHIM" ]; then
    case "$(exec_inject version --version 2>/dev/null || true)" in
      17.*)
        staged="$BASE/.inject-${pre}payload.js"
        { cat "$SHIM"; printf '\n;\n'; cat "$script"; } >"$staged" || return 1
        chmod 600 "$staged" 2>/dev/null || true
        run_script=$staged;;
    esac
  fi
  log "inject ${pre}pid=$p"
  ( exec_inject inject -p "$p" -s "$run_script" -e ) >"$BASE/${pre}inject.log" 2>&1 &
  child=$!
  printf '%s\n' "$child" >"$BASE/${pre}inject.pid"
  n=0
  while kill -0 "$child" 2>/dev/null; do
    # A completed child may remain a zombie until wait; kill -0 alone is insufficient.
    if IFS= read -r stat <"/proc/$child/stat" 2>/dev/null; then
      tail=${stat##*) }
      case "$tail" in Z\ *|X\ *|x\ *) break;; esac
    else break; fi
    n=$((n+1)); [ "$n" -lt 60 ] || { kill "$child" 2>/dev/null; break; }
    sleep 1
  done
  wait "$child"; rc=$?
  rm -f "$BASE/${pre}inject.pid"
  [ -z "$staged" ] || rm -f "$staged"
  log "inject ${pre}rc=$rc"
  [ "$rc" = 0 ] || return 1
  n=0
  while [ "$n" -lt 12 ]; do
    "$check" "$p" && return 0
    "$alive" "$p" || return 1
    n=$((n+1)); sleep 1
  done
  log "bridge did not initialize ${pre}pid=$p"
  return 1
}
launcher_step() {
  if [ -n "$armed" ] && read_start "$armed" && [ "$PROC_START" = "$stamp" ]; then
    counter=$((counter+1))
    [ "$counter" -lt 12 ] && return 0
    counter=0
    ours "$armed" && mapped "$armed" && return 0
    armed=
  fi
  if launcher; then
    armed=$TARGET; stamp=$PROC_START; counter=0
    sleep 2
    if is_launcher "$armed" && read_start "$armed" && [ "$PROC_START" = "$stamp" ] && inject "$armed"; then :;
    else armed=; sleep 20; fi
  fi
}
# A Settings page opened after injection is filtered from its first onResume; a cold start
# is reached within about a second plus the injection time.
settings_step() {
  if [ "$sback" -gt 0 ]; then sback=$((sback-1)); return 0; fi
  if [ -n "$sarmed" ] && read_start "$sarmed" && [ "$PROC_START" = "$sstamp" ]; then
    scount=$((scount+1))
    [ "$scount" -lt 60 ] && return 0
    scount=0
    ours_settings "$sarmed" && return 0
  fi
  sarmed=
  settings_app || return 0
  sstamp=$PROC_START
  if inject "$STARGET" "$BASE/settings-hook.js" ours_settings settings- is_settings; then
    sarmed=$STARGET; scount=0
  else sback=60; fi
}
# SystemUI is resident; the same supervisor reinjects after its process restarts.
systemui_step() {
  if [ "$uback" -gt 0 ]; then uback=$((uback-1)); return 0; fi
  if [ -n "$uarmed" ] && read_start "$uarmed" && [ "$PROC_START" = "$ustamp" ]; then
    ucount=$((ucount+1))
    [ "$ucount" -lt 60 ] && return 0
    ucount=0
    ours_systemui "$uarmed" && return 0
  fi
  uarmed=
  systemui_app || return 0
  ustamp=$PROC_START
  if inject "$UTARGET" "$BASE/systemui-hook.js" ours_systemui systemui- is_systemui; then
    uarmed=$UTARGET; ucount=0
  else uback=60; fi
}
run() {
  local owner active armed stamp counter
  [ ! -f /data/local/tmp/watchhide/hook.js ] && [ ! -f /data/local/tmp/watch-monet/hook.js ] || { echo 'Existing theme runtime detected'; return 1; }
  if ! mkdir "$LOCK" 2>/dev/null; then
    active=$(service_pid) && return 0
    rmdir "$LOCK" 2>/dev/null
    mkdir "$LOCK" 2>/dev/null || return 1
  fi
  printf '%s\n' "$$" >"$PIDFILE"
  read_start "$$" || return 1
  printf '%s\n' "$PROC_START" >"$STARTFILE"
  trap 'owner=""; IFS= read -r owner <"$PIDFILE"; if [ "$owner" = "$$" ]; then rm -f "$PIDFILE" "$STARTFILE"; rmdir "$LOCK"; fi; exit 0' TERM INT
  trap '' HUP
  log "service start pid=$$"
  armed=; stamp=; counter=0; sarmed=; sstamp=; scount=0; sback=0
  uarmed=; ustamp=; ucount=0; uback=0; tick=0; settings_on=; systemui_on=
  settings_wanted && settings_on=1
  systemui_wanted && systemui_on=1
  while :; do
    if [ "$tick" = 0 ]; then
      any_enabled || { stop; return 0; }
      IFS= read -r owner <"$PIDFILE" || return 1
      [ "$owner" = "$$" ] || return 0
      launcher_step
    fi
    if [ -n "$settings_on" ] || [ -n "$systemui_on" ]; then
      [ -z "$settings_on" ] || settings_step
      [ -z "$systemui_on" ] || systemui_step
      tick=$((tick+1)); [ "$tick" -lt 5 ] || tick=0
      sleep 1
    else sleep 5; fi
  done
}
status() {
  local s
  s=$(service_pid) || s=
  printf 'service_pid=%s\n' "$s"
  if launcher; then
    printf 'launcher_pid=%s\n' "$TARGET"
    if ours "$TARGET" && mapped "$TARGET"; then echo 'runtime_live=yes'; else echo 'runtime_live=no'; fi
  else echo 'launcher_pid='; echo 'runtime_live=no'; fi
  if settings_app; then
    printf 'settings_pid=%s\n' "$STARGET"
    if ours_settings "$STARGET"; then echo 'settings_live=yes'; else echo 'settings_live=no'; fi
  else echo 'settings_pid='; echo 'settings_live=no'; fi
  if systemui_app; then
    printf 'systemui_pid=%s\n' "$UTARGET"
    if ours_systemui "$UTARGET"; then echo 'systemui_live=yes'; else echo 'systemui_live=no'; fi
  else echo 'systemui_pid='; echo 'systemui_live=no'; fi
  [ ! -r "$MARK" ] || cat "$MARK"
  printf '\n'
}
stop() {
  local p child
  p=$(service_pid) && kill "$p" 2>/dev/null
  for child in inject.pid settings-inject.pid systemui-inject.pid; do
    [ -r "$BASE/$child" ] || continue
    IFS= read -r child <"$BASE/$child"
    case "$child" in ''|*[!0-9]*) :;; *) case "$(cmdline "$child")" in "$INJECT -p "*) kill "$child" 2>/dev/null;; esac;; esac
  done
  sleep 1
  # Only fixed files under this package's fixed BASE are removed.
  rm -f "$PIDFILE" "$STARTFILE" "$BASE/inject.pid" "$BASE/settings-inject.pid" "$BASE/systemui-inject.pid"
  rmdir "$LOCK" 2>/dev/null
  return 0
}
[ "$(id -u)" = 0 ] || { echo 'Root adbd required'; exit 1; }
case "${1:-status}" in
  ensure)
    [ -f "$BASE/runtime-version" ] || { echo 'Runtime not installed'; exit 1; }
    [ ! -f /data/local/tmp/watchhide/hook.js ] && [ ! -f /data/local/tmp/watch-monet/hook.js ] || { echo 'Existing theme runtime detected'; exit 1; }
    any_enabled || { echo 'All features disabled'; exit 1; }
    [ -x "$INJECT" ] && [ -r "$BASE/hook.js" ] || { echo 'Runtime files missing; reinstall the package'; exit 1; }
    [ ! -f "$BASE/modules/monet" ] || [ -r "$BASE/theme.jar" ] || { echo 'Runtime files missing; reinstall the package'; exit 1; }
    ! settings_wanted || [ -r "$BASE/settings-hook.js" ] || { echo 'Runtime files missing; reinstall the package'; exit 1; }
    ! systemui_wanted || [ -r "$BASE/systemui-hook.js" ] || { echo 'Runtime files missing; reinstall the package'; exit 1; }
    service_pid >/dev/null && { echo 'service already running'; exit 0; }
    setsid sh "$SELF" run </dev/null >/dev/null 2>&1 &
    n=0
    while [ "$n" -lt 5 ]; do
      sleep 1
      service_pid >/dev/null && { echo 'service started'; exit 0; }
      n=$((n+1))
    done
    echo 'Service startup failed; inspect service.log'; exit 1;;
  run) run;;
  status) status;;
  stop) stop;;
  restart-launcher)
    if launcher; then kill "$TARGET"; echo 'launcher restarting'; else echo 'launcher not running; no resident theme to clear'; fi;;
  *) echo 'Usage: ensure|status|stop|restart-launcher'; exit 2;;
esac
