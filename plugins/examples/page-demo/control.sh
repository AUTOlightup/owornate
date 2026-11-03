#!/system/bin/sh
# OWOrnate app-v1 example. Reads and writes only files inside OW_PLUGIN_DATA.
set -u
data=${OW_PLUGIN_DATA:?}
config=${OW_PLUGIN_CONFIG:?}
state="$data/demo-enabled"
counter="$data/demo-count"

receipt() {
  if [ -f "$state" ]; then echo 'OWORNATE_PLUGIN_V1 enabled'; else echo 'OWORNATE_PLUGIN_V1 disabled'; fi
}
enabled_json() { if [ -f "$state" ]; then echo true; else echo false; fi; }
config_bytes() { if [ -f "$config" ]; then wc -c <"$config" | tr -d ' '; else echo 0; fi; }

case "${1:-}" in
  status) receipt ;;
  enable) : >"$state" || exit 3; receipt ;;
  disable) rm -f "$state" || exit 3; receipt ;;
  configure)
    # The candidate must be readable. This example derives no system state from it.
    [ -r "$config" ] || { echo 'configuration unreadable'; exit 4; }
    receipt ;;
  uninstall)
    # Keep demo-count: uninstall cleans up behaviour, not the user's data.
    rm -f "$state" || exit 3
    receipt ;;
  ping)
    printf 'OWORNATE_APP_V1 {"pong":true,"enabled":%s,"configBytes":%s}\n' "$(enabled_json)" "$(config_bytes)" ;;
  count)
    n=0
    [ -f "$counter" ] && IFS= read -r n <"$counter"
    case "$n" in ''|*[!0-9]*) n=0 ;; esac
    n=$((n + 1))
    printf '%s\n' "$n" >"$counter" || exit 3
    printf 'OWORNATE_APP_V1 {"count":%s}\n' "$n" ;;
  *) echo "unsupported action: ${1:-}"; exit 2 ;;
esac
