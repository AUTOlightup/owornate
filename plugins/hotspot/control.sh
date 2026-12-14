#!/system/bin/sh
# 便携热点 control.sh（app-v1）。
# 管理 hostapd + dnsmasq + ip_forward + 策略路由 + iptables NAT，以及唤醒锁与自动保护守护。
set -u

data=${OW_PLUGIN_DATA:?}
config=${OW_PLUGIN_CONFIG:?}
self_script=$0

AP_IF=wlan0
UP_IF=rmnet_data0
AP_IP=192.168.43.1
AP_SUBNET=192.168.43.0/24
RULE_RET_PREF=8990
RULE_OUT_PREF=8991
STATE_KEY=owornate_hotspot_state
IND_KEY=owornate_hotspot_indicator
WAKELOCK_NAME=owornate_hotspot
LAUNCHER_PKG=com.heytap.wearable.launcher
LAUNCHER_DIR="/data/user_de/0/$LAUNCHER_PKG/files/owornate-hotspot"
CMD_DIR="$LAUNCHER_DIR/cmd"
REQ_FILE="$CMD_DIR/req"
HOOK_LIVE="$LAUNCHER_DIR/hook-live.json"
HOSTAPD_CTRL_DIR=/data/misc/wifi/hostapd
LISTENER_VER=2

intent="$data/enabled"
orig_file="$data/orig-wifi.env"
runtime_file="$data/runtime.env"
hostapd_conf=/data/local/tmp/owornate-hotspot-hostapd.conf
hostapd_pid="$data/hostapd.pid"
dnsmasq_pid="$data/dnsmasq.pid"
dnsmasq_log="$data/dnsmasq.log"
leases_file="$data/leases"
inotify_pid="$data/inotify.pid"
listener_ver_file="$data/inotify.ver"
watch_pid="$data/watch.pid"
on_req_sh="$data/on-req.sh"
last_req_file="$data/last-req.ts"
lock_dir="$data/ap.lock"

receipt() {
  if [ -f "$intent" ]; then
    echo 'OWORNATE_PLUGIN_V1 enabled'
  else
    echo 'OWORNATE_PLUGIN_V1 disabled'
  fi
}

die() { echo "$1"; exit "${2:-5}"; }
bad() { echo "配置无效：$1"; exit 4; }

json_escape_to() {
  local s=$1
  s=${s//\\/\\\\}
  s=${s//\"/\\\"}
  s=${s//$'\r'/ }
  s=${s//$'\n'/ }
  s=${s//$'\t'/ }
  ESC_OUT=$s
}

json_str_to() {
  local key=$1 rest val
  STR_OUT=''
  case "$json" in
    *"\"$key\":\""*)
      rest=${json#*\"$key\":\"}
      val=${rest%%\"*}
      case "$val" in
        *\\) return 0 ;;
      esac
      STR_OUT=$val
      ;;
  esac
}

json_val_to() {
  local key=$1 rest ch num=''
  VAL_OUT=''
  case "$json" in
    *"\"$key\":"*)
      rest=${json#*\"$key\":}
      while [ -n "$rest" ]; do
        ch=${rest%"${rest#?}"}
        case "$ch" in
          ' '|'\t')
            if [ -z "$num" ]; then
              rest=${rest#?}
              continue
            fi
            break
            ;;
          [0-9a-zA-Z-])
            num="$num$ch"
            rest=${rest#?}
            ;;
          *)
            break
            ;;
        esac
      done
      VAL_OUT=$num
      ;;
  esac
}

canonical() {
  local file=$1 line
  if [ -f "$file" ]; then
    json=''
    while IFS= read -r line || [ -n "$line" ]; do
      json="$json$line"
      [ "${#json}" -le 16384 ] || bad '超过 16KiB'
    done < "$file"
    [ -n "$json" ] || json='{}'
  else
    json='{}'
  fi
  case "$json" in '{'*'}') ;; *) bad '不是 JSON 对象';; esac

  json_str_to ssid
  CFG_SSID=$STR_OUT
  [ -n "$CFG_SSID" ] || CFG_SSID='OW2-Hotspot'
  [ "${#CFG_SSID}" -le 32 ] || bad 'ssid 最多 32 字符'
  case "$CFG_SSID" in *\\*|*\"*|*\`*|*\$*) bad 'ssid 含非法字符';; esac

  json_str_to password
  CFG_PASSWORD=$STR_OUT
  [ -n "$CFG_PASSWORD" ] || CFG_PASSWORD='ow2hotspot'
  [ "${#CFG_PASSWORD}" -ge 8 ] && [ "${#CFG_PASSWORD}" -le 63 ] || bad '密码需 8-63 位'
  case "$CFG_PASSWORD" in *' '*|*'	'*|*\\*|*\"*|*\`*|*\$*) bad '密码含非法字符或空白';; esac

  json_val_to channel
  CFG_CHANNEL=$VAL_OUT
  case "$CFG_CHANNEL" in ''|6) CFG_CHANNEL=6;; 1|11) ;; *) bad '信道仅支持 1/6/11';; esac

  json_str_to wifiMode
  CFG_WIFI_MODE=$STR_OUT
  case "$CFG_WIFI_MODE" in ''|n) CFG_WIFI_MODE=n;; g) ;; *) bad 'wifiMode 仅支持 n/g';; esac

  json_str_to dnsMode
  CFG_DNS_MODE=$STR_OUT
  case "$CFG_DNS_MODE" in ''|auto) CFG_DNS_MODE=auto;; cn|global) ;; *) bad 'dnsMode 仅支持 auto/cn/global';; esac

  json_val_to keepAwake
  CFG_KEEP_AWAKE=$VAL_OUT
  case "$CFG_KEEP_AWAKE" in ''|true) CFG_KEEP_AWAKE=true;; false) ;; *) bad 'keepAwake 需为布尔值';; esac

  json_val_to idleMinutes
  CFG_IDLE_MINUTES=$VAL_OUT
  case "$CFG_IDLE_MINUTES" in ''|10) CFG_IDLE_MINUTES=10;; 0|5|15|30) ;; *) bad 'idleMinutes 仅支持 0/5/10/15/30';; esac

  json_val_to minBattery
  CFG_MIN_BATTERY=$VAL_OUT
  case "$CFG_MIN_BATTERY" in ''|20) CFG_MIN_BATTERY=20;; 0|15|30) ;; *) bad 'minBattery 仅支持 0/15/20/30';; esac

  json_val_to maxTempC
  CFG_MAX_TEMP_C=$VAL_OUT
  case "$CFG_MAX_TEMP_C" in ''|42) CFG_MAX_TEMP_C=42;; 0|40|45) ;; *) bad 'maxTempC 仅支持 0/40/42/45';; esac

  json_val_to showIndicator
  CFG_SHOW_INDICATOR=$VAL_OUT
  case "$CFG_SHOW_INDICATOR" in ''|true) CFG_SHOW_INDICATOR=true;; false) ;; *) bad 'showIndicator 需为布尔值';; esac
}

acquire_lock() {
  mkdir -p "$data" || return 1
  local i=0 owner
  while [ "$i" -lt 20 ]; do
    if mkdir "$lock_dir" 2>/dev/null; then
      printf '%s\n' "$$" > "$lock_dir/pid" 2>/dev/null || true
      return 0
    fi
    if [ -f "$lock_dir/pid" ]; then
      owner=$(cat "$lock_dir/pid" 2>/dev/null || true)
      if [ -n "$owner" ] && ! kill -0 "$owner" 2>/dev/null; then
        rm -rf "$lock_dir" 2>/dev/null || true
        continue
      fi
    fi
    sleep 1
    i=$((i + 1))
  done
  return 1
}

release_lock() {
  rm -rf "$lock_dir" 2>/dev/null || true
}

publish_state() {
  settings put system "$STATE_KEY" "$1" >/dev/null 2>&1 || true
}

sync_indicator() {
  if [ "$CFG_SHOW_INDICATOR" = true ]; then
    settings put system "$IND_KEY" 1 >/dev/null 2>&1 || true
  else
    settings put system "$IND_KEY" 0 >/dev/null 2>&1 || true
  fi
}

read_runtime() {
  ACTUAL_MODE=''
  UP_TABLE=''
  LAST_STOP_REASON=''
  LAST_ERROR=''
  STARTED_AT=0
  RUN_SSID=''
  RUN_PASS=''
  RUN_CHANNEL=''
  RUN_MODE=''
  RUN_DNS=''
  RUN_AWAKE=''
  if [ -f "$runtime_file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        ACTUAL_MODE=*) ACTUAL_MODE=${line#ACTUAL_MODE=};;
        UP_TABLE=*) UP_TABLE=${line#UP_TABLE=};;
        LAST_STOP_REASON=*) LAST_STOP_REASON=${line#LAST_STOP_REASON=};;
        LAST_ERROR=*) LAST_ERROR=${line#LAST_ERROR=};;
        STARTED_AT=*) STARTED_AT=${line#STARTED_AT=};;
        RUN_SSID=*) RUN_SSID=${line#RUN_SSID=};;
        RUN_PASS=*) RUN_PASS=${line#RUN_PASS=};;
        RUN_CHANNEL=*) RUN_CHANNEL=${line#RUN_CHANNEL=};;
        RUN_MODE=*) RUN_MODE=${line#RUN_MODE=};;
        RUN_DNS=*) RUN_DNS=${line#RUN_DNS=};;
        RUN_AWAKE=*) RUN_AWAKE=${line#RUN_AWAKE=};;
      esac
    done < "$runtime_file"
  fi
}

write_runtime() {
  mkdir -p "$data" || return 1
  cat << EOF > "$runtime_file.new"
ACTUAL_MODE=$ACTUAL_MODE
UP_TABLE=$UP_TABLE
LAST_STOP_REASON=$LAST_STOP_REASON
LAST_ERROR=$LAST_ERROR
STARTED_AT=$STARTED_AT
RUN_SSID=$RUN_SSID
RUN_PASS=$RUN_PASS
RUN_CHANNEL=$RUN_CHANNEL
RUN_MODE=$RUN_MODE
RUN_DNS=$RUN_DNS
RUN_AWAKE=$RUN_AWAKE
EOF
  mv -f "$runtime_file.new" "$runtime_file"
}

is_pid_alive() {
  local f=$1 p
  [ -f "$f" ] || return 1
  p=$(cat "$f" 2>/dev/null || true)
  [ -n "$p" ] && kill -0 "$p" 2>/dev/null
}

is_ap_running() {
  is_pid_alive "$hostapd_pid" && is_pid_alive "$dnsmasq_pid"
}

cleanup_net() {
  while ip rule del pref "$RULE_RET_PREF" 2>/dev/null; do :; done
  while ip rule del pref "$RULE_OUT_PREF" 2>/dev/null; do :; done
  while iptables -D INPUT -i "$AP_IF" -p udp --dport 67:68 -j ACCEPT 2>/dev/null; do :; done
  while iptables -D FORWARD -i "$AP_IF" -o "$UP_IF" -j ACCEPT 2>/dev/null; do :; done
  while iptables -D FORWARD -i "$UP_IF" -o "$AP_IF" -m state --state RELATED,ESTABLISHED -j ACCEPT 2>/dev/null; do :; done
  while iptables -t nat -D POSTROUTING -s "$AP_SUBNET" -o "$UP_IF" -j MASQUERADE 2>/dev/null; do :; done
  echo 0 > /proc/sys/net/ipv4/ip_forward 2>/dev/null || true
}

kill_ap_daemons() {
  local f p
  for f in "$watch_pid" "$hostapd_pid" "$dnsmasq_pid"; do
    if [ -f "$f" ]; then
      p=$(cat "$f" 2>/dev/null || true)
      [ -n "$p" ] && kill "$p" 2>/dev/null || true
    fi
  done
  pkill -x hostapd 2>/dev/null || true
  pkill -x dnsmasq 2>/dev/null || true
  sleep 1
  pkill -9 -x hostapd 2>/dev/null || true
  pkill -9 -x dnsmasq 2>/dev/null || true
  rm -f "$watch_pid" "$hostapd_pid" "$dnsmasq_pid"
}

save_orig_wifi() {
  [ -f "$orig_file" ] && return 0
  local won wscan
  won=$(settings get global wifi_on 2>/dev/null || echo 0)
  wscan=$(settings get global wifi_scan_always_enabled 2>/dev/null || echo 1)
  case "$won" in 0|1) ;; *) won=0;; esac
  case "$wscan" in 0|1) ;; *) wscan=1;; esac
  printf 'ORIG_WIFI_ON=%s\nORIG_WIFI_SCAN=%s\n' "$won" "$wscan" > "$orig_file.new" &&
    mv -f "$orig_file.new" "$orig_file"
}

restore_orig_wifi() {
  local won=0 wscan=1 line
  if [ -f "$orig_file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        ORIG_WIFI_ON=*) won=${line#ORIG_WIFI_ON=};;
        ORIG_WIFI_SCAN=*) wscan=${line#ORIG_WIFI_SCAN=};;
      esac
    done < "$orig_file"
    rm -f "$orig_file"
  else
    return 0
  fi
  settings put global wifi_scan_always_enabled "$wscan" >/dev/null 2>&1 || true
  if [ "$won" = "1" ]; then
    svc wifi enable >/dev/null 2>&1 || true
  elif [ "$wscan" = "1" ]; then
    svc wifi enable >/dev/null 2>&1 || true
    sleep 2
    svc wifi disable >/dev/null 2>&1 || true
  fi
}

resolve_dns() {
  if [ "$CFG_DNS_MODE" = "cn" ]; then
    echo '223.5.5.5,119.29.29.29'
    return 0
  fi
  if [ "$CFG_DNS_MODE" = "global" ]; then
    echo '1.1.1.1,8.8.8.8'
    return 0
  fi
  local d1 d2 list=''
  d1=$(getprop net.dns1 2>/dev/null || true)
  d2=$(getprop net.dns2 2>/dev/null || true)
  case "$d1" in [0-9]*.[0-9]*.[0-9]*.[0-9]*) list="$d1";; esac
  case "$d2" in [0-9]*.[0-9]*.[0-9]*.[0-9]*)
    if [ -n "$list" ]; then list="$list,$d2"; else list="$d2"; fi
    ;;
  esac
  if [ -z "$list" ]; then
    echo '223.5.5.5,114.114.114.114'
  elif [ "${list#*,}" = "$list" ]; then
    echo "$list,223.5.5.5"
  else
    echo "$list"
  fi
}

find_uplink_table() {
  local tbl
  ip addr show "$UP_IF" 2>/dev/null | grep -q 'inet ' || return 1
  tbl=$(ip route show table all 2>/dev/null | grep "default .* dev $UP_IF" | sed -n 's/.* table \([0-9][0-9]*\).*/\1/p' | head -n 1)
  if [ -z "$tbl" ] && ip route show table 1009 2>/dev/null | grep -q "default .* dev $UP_IF"; then
    tbl=1009
  fi
  [ -n "$tbl" ] || return 1
  echo "$tbl"
}

write_hostapd_conf() {
  local mode=$1
  cat << EOF > "$hostapd_conf"
interface=$AP_IF
driver=nl80211
ctrl_interface=$HOSTAPD_CTRL_DIR
ssid=$CFG_SSID
hw_mode=g
channel=$CFG_CHANNEL
wmm_enabled=1
auth_algs=1
wpa=2
wpa_passphrase=$CFG_PASSWORD
wpa_key_mgmt=WPA-PSK
rsn_pairwise=CCMP
EOF
  if [ "$mode" = "n" ]; then
    echo 'ieee80211n=1' >> "$hostapd_conf"
  fi
  chmod 644 "$hostapd_conf"
}

try_start_hostapd() {
  local mode=$1 i=0 hp
  write_hostapd_conf "$mode"
  /vendor/bin/hostapd -dd "$hostapd_conf" < /dev/null > /dev/null 2>&1 &
  hp=$!
  echo "$hp" > "$hostapd_pid"
  while [ "$i" -lt 6 ]; do
    if hostapd_cli -p "$HOSTAPD_CTRL_DIR" status 2>/dev/null | grep -q '^state=ENABLED'; then
      return 0
    fi
    if ! kill -0 "$hp" 2>/dev/null; then
      break
    fi
    sleep 1
    i=$((i + 1))
  done
  kill "$hp" 2>/dev/null || true
  sleep 1
  kill -9 "$hp" 2>/dev/null || true
  rm -f "$hostapd_pid"
  return 1
}

read_battery() {
  IFS= read -r BAT_CAP < /sys/class/power_supply/battery/capacity 2>/dev/null || BAT_CAP=100
  IFS= read -r BAT_STAT < /sys/class/power_supply/battery/status 2>/dev/null || BAT_STAT=Unknown
  IFS= read -r BAT_TEMP < /sys/class/power_supply/battery/temp 2>/dev/null || BAT_TEMP=250
  case "$BAT_CAP" in ''|*[!0-9]*) BAT_CAP=100;; esac
  case "$BAT_TEMP" in ''|*[!0-9-]*) BAT_TEMP=250;; esac
}

ap_stop_inner() {
  local reason=${1:-manual} err_msg=${2:-}
  kill_ap_daemons
  echo "$WAKELOCK_NAME" > /sys/power/wake_unlock 2>/dev/null || true
  cleanup_net
  ip addr flush dev "$AP_IF" 2>/dev/null || true
  rm -f "$hostapd_conf" "$leases_file" "$HOSTAPD_CTRL_DIR/$AP_IF"
  restore_orig_wifi
  read_runtime
  LAST_STOP_REASON="$reason"
  LAST_ERROR="$err_msg"
  ACTUAL_MODE=''
  UP_TABLE=''
  write_runtime
  if [ -f "$intent" ]; then
    publish_state off
  else
    publish_state disabled
  fi
}

ap_start_inner() {
  read_runtime
  LAST_ERROR=''
  local tbl dns_list dp
  tbl=$(find_uplink_table || true)
  if [ -z "$tbl" ]; then
    LAST_ERROR='未检测到可用的 eSIM 移动网络'
    write_runtime
    echo "$LAST_ERROR"
    return 1
  fi
  read_battery
  if [ "$CFG_MIN_BATTERY" -gt 0 ] && [ "$BAT_STAT" = "Discharging" ] && [ "$BAT_CAP" -le "$CFG_MIN_BATTERY" ]; then
    LAST_ERROR="电量过低（当前 ${BAT_CAP}%）"
    write_runtime
    echo "$LAST_ERROR"
    return 1
  fi
  if [ "$CFG_MAX_TEMP_C" -gt 0 ] && [ "$BAT_TEMP" -ge $((CFG_MAX_TEMP_C * 10)) ]; then
    LAST_ERROR="电池温度过高（$((BAT_TEMP / 10)).$((BAT_TEMP % 10))°C）"
    write_runtime
    echo "$LAST_ERROR"
    return 1
  fi

  publish_state starting
  save_orig_wifi
  kill_ap_daemons
  cleanup_net

  settings put global wifi_scan_always_enabled 0 >/dev/null 2>&1 || true
  if [ "$(settings get global wifi_on 2>/dev/null)" = "1" ]; then
    svc wifi disable >/dev/null 2>&1 || true
    sleep 1
  fi
  if pgrep -x wpa_supplicant >/dev/null 2>&1; then
    stop wpa_supplicant >/dev/null 2>&1 || true
    sleep 1
  fi
  ip link set "$AP_IF" up 2>/dev/null || true
  sleep 1

  if [ "$CFG_WIFI_MODE" = "n" ]; then
    if try_start_hostapd n; then
      ACTUAL_MODE=n
    elif try_start_hostapd g; then
      ACTUAL_MODE=g_fallback
    else
      LAST_ERROR='hostapd 启动失败'
      ap_stop_inner "start_failed" "$LAST_ERROR"
      echo "$LAST_ERROR"
      return 1
    fi
  else
    if try_start_hostapd g; then
      ACTUAL_MODE=g
    else
      LAST_ERROR='hostapd 启动失败'
      ap_stop_inner "start_failed" "$LAST_ERROR"
      echo "$LAST_ERROR"
      return 1
    fi
  fi

  ip addr flush dev "$AP_IF" 2>/dev/null || true
  ip addr add "${AP_IP}/24" dev "$AP_IF" || { LAST_ERROR='配置 wlan0 IP 失败'; ap_stop_inner "ip_failed" "$LAST_ERROR"; echo "$LAST_ERROR"; return 1; }
  ip link set "$AP_IF" up || true

  dns_list=$(resolve_dns)
  : > "$leases_file"
  chmod 666 "$leases_file"
  /system/bin/dnsmasq --no-daemon --user=root --no-resolv --no-poll --port=0 \
    --interface="$AP_IF" --bind-interfaces \
    --dhcp-range=192.168.43.10,192.168.43.99,12h \
    --dhcp-option=3,"$AP_IP" \
    --dhcp-option=6,"$dns_list" \
    --dhcp-leasefile="$leases_file" \
    --pid-file="$dnsmasq_pid" < /dev/null > "$dnsmasq_log" 2>&1 &
  dp=$!
  echo "$dp" > "$dnsmasq_pid"
  sleep 1
  if ! kill -0 "$dp" 2>/dev/null; then
    LAST_ERROR='dnsmasq 启动失败'
    ap_stop_inner "dnsmasq_failed" "$LAST_ERROR"
    echo "$LAST_ERROR"
    return 1
  fi

  echo 1 > /proc/sys/net/ipv4/ip_forward
  ip rule add pref "$RULE_RET_PREF" to "$AP_SUBNET" lookup main
  ip rule add pref "$RULE_OUT_PREF" iif "$AP_IF" lookup "$tbl"
  iptables -I INPUT 1 -i "$AP_IF" -p udp --dport 67:68 -j ACCEPT
  iptables -I FORWARD 1 -i "$UP_IF" -o "$AP_IF" -m state --state RELATED,ESTABLISHED -j ACCEPT
  iptables -I FORWARD 1 -i "$AP_IF" -o "$UP_IF" -j ACCEPT
  iptables -t nat -I POSTROUTING 1 -s "$AP_SUBNET" -o "$UP_IF" -j MASQUERADE

  if [ "$CFG_KEEP_AWAKE" = true ]; then
    echo "$WAKELOCK_NAME" > /sys/power/wake_lock 2>/dev/null || true
  fi

  UP_TABLE="$tbl"
  LAST_STOP_REASON=''
  STARTED_AT=$(date +%s 2>/dev/null || echo 0)
  RUN_SSID="$CFG_SSID"
  RUN_PASS="$CFG_PASSWORD"
  RUN_CHANNEL="$CFG_CHANNEL"
  RUN_MODE="$CFG_WIFI_MODE"
  RUN_DNS="$CFG_DNS_MODE"
  RUN_AWAKE="$CFG_KEEP_AWAKE"
  write_runtime
  sync_indicator
  publish_state "on:0"

  OW_PLUGIN_DATA="$data" OW_PLUGIN_CONFIG="$config" sh "$self_script" _watch < /dev/null > /dev/null 2>&1 &
  echo "$!" > "$watch_pid"
  return 0
}

ensure_listener() {
  local cur_ver='' owner old_p=''
  if [ -d "$CMD_DIR" ] && [ -f "$listener_ver_file" ]; then
    IFS= read -r cur_ver < "$listener_ver_file" 2>/dev/null || cur_ver=''
    if [ "$cur_ver" = "$LISTENER_VER" ] && is_pid_alive "$inotify_pid"; then
      return 0
    fi
  fi
  mkdir -p "$LAUNCHER_DIR" "$CMD_DIR"
  chmod 775 "$LAUNCHER_DIR" "$CMD_DIR" 2>/dev/null || true
  owner=$(stat -c '%u:%g' "/data/user_de/0/$LAUNCHER_PKG/files" 2>/dev/null || true)
  [ -n "$owner" ] && chown "$owner" "$LAUNCHER_DIR" "$CMD_DIR" 2>/dev/null || true
  if [ -f "$inotify_pid" ]; then
    IFS= read -r old_p < "$inotify_pid" 2>/dev/null || old_p=''
    [ -n "$old_p" ] && kill "$old_p" 2>/dev/null || true
    rm -f "$inotify_pid"
  fi
  cat << EOF > "$on_req_sh"
#!/system/bin/sh
[ "\$3" = "req" ] || exit 0
OW_PLUGIN_DATA='$data' OW_PLUGIN_CONFIG='$config' sh '$self_script' _req < /dev/null > /dev/null 2>&1 &
EOF
  chmod 755 "$on_req_sh"
  printf '%s\n' "$LISTENER_VER" > "$listener_ver_file"
  rm -f "$LAUNCHER_DIR/req"
  nohup /system/bin/inotifyd "$on_req_sh" "$CMD_DIR:nwm" < /dev/null > /dev/null 2>&1 &
  echo "$!" > "$inotify_pid"
}

stop_listener() {
  if [ -f "$inotify_pid" ]; then
    local p
    IFS= read -r p < "$inotify_pid" 2>/dev/null || p=''
    [ -n "$p" ] && kill "$p" 2>/dev/null || true
    rm -f "$inotify_pid"
  fi
  rm -f "$on_req_sh" "$listener_ver_file" "$REQ_FILE" "$LAUNCHER_DIR/req" "$last_req_file"
}

handle_req() {
  [ -f "$intent" ] || return 0
  [ -f "$REQ_FILE" ] || return 0
  local raw ts cmd prev
  raw=$(cat "$REQ_FILE" 2>/dev/null || true)
  rm -f "$REQ_FILE"
  ts=${raw%%:*}
  cmd=${raw#*:}
  case "$ts" in ''|*[!0-9]*) return 0;; esac
  prev=$(cat "$last_req_file" 2>/dev/null || true)
  [ "$ts" = "$prev" ] && return 0
  printf '%s\n' "$ts" > "$last_req_file"

  if [ "$cmd" = "open_page" ]; then
    am start --user 0 -n dev.codex.watchworkshop/.PluginEntryActivity --es pluginId dev.owornate.hotspot >/dev/null 2>&1 || true
    return 0
  fi

  canonical "$config" 2>/dev/null || return 0
  acquire_lock || return 0
  if [ "$cmd" = "toggle" ]; then
    if is_ap_running; then
      ap_stop_inner "tile"
    else
      ap_start_inner || true
    fi
  elif [ "$cmd" = "start" ]; then
    is_ap_running || ap_start_inner || true
  elif [ "$cmd" = "stop" ]; then
    if is_ap_running || is_pid_alive "$hostapd_pid" || is_pid_alive "$dnsmasq_pid" || [ -f "$orig_file" ]; then
      ap_stop_inner "indicator"
    fi
  fi
  release_lock
}

watch_loop() {
  local idle_secs=0 no_up=0 last_sta=-1 sta new_tbl
  read_runtime
  while [ -f "$intent" ] && is_ap_running; do
    sleep 15
    [ -f "$intent" ] || break
    if ! is_ap_running; then
      acquire_lock && { ap_stop_inner "process_exited"; release_lock; }
      break
    fi

    canonical "$config" 2>/dev/null || true
    new_tbl=$(find_uplink_table || true)
    if [ -z "$new_tbl" ]; then
      no_up=$((no_up + 1))
      if [ "$no_up" -ge 3 ]; then
        acquire_lock && { ap_stop_inner "no_uplink"; release_lock; }
        break
      fi
    else
      no_up=0
      if [ "$new_tbl" != "$UP_TABLE" ]; then
        while ip rule del pref "$RULE_OUT_PREF" 2>/dev/null; do :; done
        ip rule add pref "$RULE_OUT_PREF" iif "$AP_IF" lookup "$new_tbl"
        UP_TABLE="$new_tbl"
        write_runtime
      fi
    fi

    sta=$(hostapd_cli -p "$HOSTAPD_CTRL_DIR" status 2>/dev/null | sed -n 's/^num_sta\[0\]=//p' | head -n 1)
    case "$sta" in ''|*[!0-9]*) sta=0;; esac
    if [ "$sta" != "$last_sta" ]; then
      publish_state "on:$sta"
      last_sta=$sta
    fi

    if [ "$CFG_IDLE_MINUTES" -gt 0 ] && [ "$sta" -eq 0 ]; then
      idle_secs=$((idle_secs + 15))
      if [ "$idle_secs" -ge $((CFG_IDLE_MINUTES * 60)) ]; then
        acquire_lock && { ap_stop_inner "idle"; release_lock; }
        break
      fi
    else
      idle_secs=0
    fi

    read_battery
    if [ "$CFG_MIN_BATTERY" -gt 0 ] && [ "$BAT_STAT" = "Discharging" ] && [ "$BAT_CAP" -le "$CFG_MIN_BATTERY" ]; then
      acquire_lock && { ap_stop_inner "low_battery"; release_lock; }
      break
    fi
    if [ "$CFG_MAX_TEMP_C" -gt 0 ] && [ "$BAT_TEMP" -ge $((CFG_MAX_TEMP_C * 10)) ]; then
      acquire_lock && { ap_stop_inner "overheat"; release_lock; }
      break
    fi
  done
}

emit_state() {
  local enabled=false ap_active=false hook_live=false sta_count=0 tx_bytes=0 rx_bytes=0
  local lp rec_pid='' hook_raw='' rest='' clients_json='' line mac ip name first=1
  local esc_mode esc_ssid esc_bat esc_reason esc_err esc_name esc_ip esc_mac
  [ -f "$intent" ] && enabled=true
  is_ap_running && ap_active=true
  read_runtime
  read_battery

  set -- $(pidof "$LAUNCHER_PKG" 2>/dev/null)
  lp=${1:-}
  if [ -n "$lp" ] && [ -r "$HOOK_LIVE" ]; then
    IFS= read -r hook_raw < "$HOOK_LIVE" 2>/dev/null || hook_raw=''
    case "$hook_raw" in
      *'"pid":'*)
        rest=${hook_raw#*\"pid\":}
        rec_pid=${rest%%[,}]*}
        ;;
    esac
    [ "$rec_pid" = "$lp" ] && hook_live=true
  fi

  if [ "$ap_active" = true ]; then
    while IFS= read -r line; do
      case "$line" in
        num_sta\[0\]=*) sta_count=${line#num_sta[0]=}; break ;;
      esac
    done << EOF
$(hostapd_cli -p "$HOSTAPD_CTRL_DIR" status 2>/dev/null || true)
EOF
    case "$sta_count" in ''|*[!0-9]*) sta_count=0;; esac

    while IFS= read -r line; do
      set -- $line
      [ $# -ge 8 ] || continue
      case "$line" in
        *" $AP_IF "*" $UP_IF "*) [ "$tx_bytes" -eq 0 ] && tx_bytes=$2 ;;
        *" $UP_IF "*" $AP_IF "*) [ "$rx_bytes" -eq 0 ] && rx_bytes=$2 ;;
      esac
    done << EOF
$(iptables -L FORWARD -v -n -x 2>/dev/null || true)
EOF
    case "$tx_bytes" in ''|*[!0-9]*) tx_bytes=0;; esac
    case "$rx_bytes" in ''|*[!0-9]*) rx_bytes=0;; esac

    if [ -f "$leases_file" ]; then
      while IFS= read -r line || [ -n "$line" ]; do
        set -- $line
        mac=${2:-}
        ip=${3:-}
        name=${4:-}
        [ -n "$ip" ] || continue
        [ "$name" = "*" ] || [ -z "$name" ] && name="$ip"
        [ "$first" -eq 1 ] && first=0 || clients_json="$clients_json,"
        json_escape_to "$name"; esc_name=$ESC_OUT
        json_escape_to "$ip"; esc_ip=$ESC_OUT
        json_escape_to "$mac"; esc_mac=$ESC_OUT
        clients_json="$clients_json{\"name\":\"$esc_name\",\"ip\":\"$esc_ip\",\"mac\":\"$esc_mac\"}"
      done < "$leases_file"
    fi
  fi

  json_escape_to "$ACTUAL_MODE"; esc_mode=$ESC_OUT
  json_escape_to "$CFG_SSID"; esc_ssid=$ESC_OUT
  json_escape_to "$BAT_STAT"; esc_bat=$ESC_OUT
  json_escape_to "$LAST_STOP_REASON"; esc_reason=$ESC_OUT
  json_escape_to "$LAST_ERROR"; esc_err=$ESC_OUT

  printf 'OWORNATE_APP_V1 {"enabled":%s,"apActive":%s,"hookLive":%s,"actualMode":"%s","ssid":"%s","channel":%s,"staCount":%s,"txBytes":%s,"rxBytes":%s,"batteryPct":%s,"batteryStatus":"%s","tempDeciC":%s,"lastStopReason":"%s","lastError":"%s","clients":[%s]}\n' \
    "$enabled" "$ap_active" "$hook_live" "$esc_mode" "$esc_ssid" "$CFG_CHANNEL" \
    "$sta_count" "$tx_bytes" "$rx_bytes" "$BAT_CAP" "$esc_bat" "$BAT_TEMP" \
    "$esc_reason" "$esc_err" "$clients_json"
}

case "${1:-}" in
  status)
    [ -f "$intent" ] && ensure_listener >/dev/null 2>&1 || true
    receipt ;;
  enable)
    canonical "$config"
    : > "$intent" || die '无法写入启用标记' 3
    ensure_listener
    sync_indicator
    if is_ap_running; then
      publish_state "on:0"
    else
      publish_state off
    fi
    receipt ;;
  restore)
    kill_ap_daemons
    echo "$WAKELOCK_NAME" > /sys/power/wake_unlock 2>/dev/null || true
    cleanup_net
    if [ -f "$intent" ]; then
      canonical "$config" 2>/dev/null || canonical /dev/null
      ensure_listener
      sync_indicator
      publish_state off
    fi
    receipt ;;
  disable)
    acquire_lock || true
    ap_stop_inner "plugin_disabled"
    release_lock
    stop_listener
    publish_state disabled
    rm -f "$intent" || die '无法移除启用标记' 3
    receipt ;;
  configure)
    canonical "$config"
    sync_indicator
    [ -f "$intent" ] && ensure_listener
    if [ -f "$intent" ] && is_ap_running; then
      read_runtime
      if [ "$RUN_AWAKE" != "$CFG_KEEP_AWAKE" ]; then
        if [ "$CFG_KEEP_AWAKE" = true ]; then
          echo "$WAKELOCK_NAME" > /sys/power/wake_lock 2>/dev/null || true
        else
          echo "$WAKELOCK_NAME" > /sys/power/wake_unlock 2>/dev/null || true
        fi
        RUN_AWAKE="$CFG_KEEP_AWAKE"
        write_runtime
      fi
      if [ "$RUN_SSID" != "$CFG_SSID" ] || [ "$RUN_PASS" != "$CFG_PASSWORD" ] || \
         [ "$RUN_CHANNEL" != "$CFG_CHANNEL" ] || [ "$RUN_MODE" != "$CFG_WIFI_MODE" ] || \
         [ "$RUN_DNS" != "$CFG_DNS_MODE" ]; then
        acquire_lock || die '操作忙，请重试' 5
        ap_stop_inner "reconfigure"
        ap_start_inner || { release_lock; die "${LAST_ERROR:-重启热点失败}" 5; }
        release_lock
      fi
    fi
    receipt ;;
  uninstall)
    acquire_lock || true
    ap_stop_inner "uninstall"
    release_lock
    stop_listener
    settings delete system "$STATE_KEY" >/dev/null 2>&1 || true
    settings delete system "$IND_KEY" >/dev/null 2>&1 || true
    rm -rf "$LAUNCHER_DIR" "$runtime_file" "$orig_file" "$hostapd_conf" "$leases_file" "$dnsmasq_log" "$lock_dir"
    rm -f "$intent" || true
    receipt ;;
  state)
    canonical "$config" 2>/dev/null || canonical /dev/null
    [ -f "$intent" ] && ensure_listener
    emit_state ;;
  start_ap)
    [ -f "$intent" ] || die '请先启用插件' 4
    canonical "$config"
    acquire_lock || die '操作忙，请重试' 5
    if ! is_ap_running; then
      ap_start_inner || { release_lock; die "${LAST_ERROR:-开启热点失败}" 5; }
    fi
    release_lock
    emit_state ;;
  stop_ap)
    canonical "$config" 2>/dev/null || canonical /dev/null
    acquire_lock || die '操作忙，请重试' 5
    is_ap_running && ap_stop_inner "manual"
    release_lock
    emit_state ;;
  _req)
    handle_req ;;
  _watch)
    watch_loop ;;
  *)
    echo "unsupported action: ${1:-}"
    exit 2 ;;
esac
