#!/system/bin/sh
# Only the named root process is controlled. No periodic loop.
BASE=/data/local/tmp/wearqq-powerguard
export CLASSPATH="$BASE/guard.jar"
alive() {
  p=$(cat "$BASE/pid" 2>/dev/null)
  case "$p" in ''|*[!0-9]*) return 1;; esac
  [ -r "/proc/$p/cmdline" ] || return 1
  tr '\000' ' ' <"/proc/$p/cmdline" | grep -q '^wearqq_powerguard ' || return 1
  kill -0 "$p" 2>/dev/null
}
start() {
  alive && return 0
  if [ -f "$BASE/daemon.log" ]; then mv -f "$BASE/daemon.log" "$BASE/daemon.previous.log"; fi
  nohup /system/bin/app_process /system/bin --nice-name=wearqq_powerguard PowerGuard </dev/null >>"$BASE/daemon.log" 2>&1 &
}
case "${1:-status}" in
 ensure) [ -f "$BASE/enabled" ] && start; exit 0 ;;
 sync)
   start
   n=0
   while [ "$n" -lt 30 ]; do
     p=$(cat "$BASE/pid" 2>/dev/null)
     if alive && [ "$(cat "$BASE/ready" 2>/dev/null)" = "$p" ]; then
       printf 'context-sync\n' >"$BASE/control"
       exit 0
     fi
     n=$((n + 1)); sleep 0.1
   done
   echo 'context-sync: daemon not ready'; exit 1 ;;
 observe) start ;;
 enable) printf '1\n' >"$BASE/enabled"; start; printf 'enable\n' >"$BASE/control" ;;
 disable) rm -f "$BASE/enabled"; if alive; then printf 'disable\n' >"$BASE/control"; else
   if [ -f "$BASE/paused" ]; then
     nohup /system/bin/app_process /system/bin --nice-name=wearqq_powerguard PowerGuard restore </dev/null >>"$BASE/daemon.log" 2>&1 &
   fi
 fi ;;
 resume) if alive; then printf 'resume\n' >"$BASE/control"; fi ;;
 pause) if alive; then printf 'pause\n' >"$BASE/control"; fi ;;
 status) if alive; then echo 'daemon=running'; else echo 'daemon=absent'; fi; cat "$BASE/status" 2>/dev/null ;;
 exit) if alive; then printf 'exit\n' >"$BASE/control"; fi ;;
 *) echo 'usage: guard.sh ensure|sync|observe|enable|disable|pause|resume|status|exit'; exit 2 ;;
esac
