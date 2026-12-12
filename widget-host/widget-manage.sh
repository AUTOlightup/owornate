#!/system/bin/sh
# Fixed payload and actions only; invoked by the authorized manager.
#   status      host only: available / installed / ready (read-only)
#   check       host + boot whitelist: present / missing / unavailable (read-only)
#   keepalive   add this app to the boot whitelist once (explicit write)
#   repair      keepalive + host, no Launcher reload (explicit repair)
#   breeno-hide negative-one-screen hides the Breeno row (writes Settings.System)
#   breeno-show restore the Breeno row
#   install     replace the shared Hook with v13, reload Launcher once, then keepalive
#   capture-status / capture-install: capture buttons, no whitelist write
#   migrate / rollback-v13   one-time move of a known v13 environment to hook v14 (the one-key-hide
#               responsibilities leave the shared hook) and back; see docs/HIDE-MIGRATION.md
#   plugin <kind|status|fresh|install|enable|disable|update|uninstall> <id>
#               app-v1 resident components on a v14 environment (same vocabulary as runtime-manage.sh)
set -eu
BASE=/data/local/tmp/watchhide
SOURCE=/data/user/0/dev.codex.watchworkshop/files/widget-host
LAUNCHER=com.heytap.wearable.launcher
PKG=dev.codex.watchworkshop
SYS=/data/system/sys_process_switch_list.xml
V9=6e46e44d3b4f5fc2162b60dd90b5de2b3c2e4f4cfcf50d87eee5c5071883f722
V10=0a5654f86c5fa2570d74f9877ff9abe974dcb82ba71c66869b4607f09182c07d
V11=9b8116a64219e919e0f76777f9bbefb4f42821e651a337d109a21a3a457823f1
V12=4bc93055211b1c070155b45808955b6e41380c51edc63010ba8f0f759c508ac0
V13=d0d3406f1ce940f20f2089b2962c41d5eb0830249cd781887f37fecc90c088d7
THEME=706205ab96a67bfca062bca5152f89fe7cfaddc5ed9db2fe121d1697723dca74
V13_INITIAL=aff84e9105a66738234398db5e5beef4fd67b384a804308479cfda472ef349a1
V13_CODE21=fdbf56b324eb29fd37f9d92644b051194503024ea34fcca4b1ddcdd9ecb3d46a
V13_CODE22=46b4ae970215c889e36524c3969b66e45bba45100afd973daae07947f531ea19
V14=417f6efe67882cb4a4ba82b41ac732f2ea20cb93e015ba5bde8bf794f1dc0c0c
V14_LEN=47953
# Public foundation pins; keep equal to standalone/runtime-manage.sh.
CORE_SHA=3729267f6fdd08bb200510b04f84a7166c55bc5c876405befd68091b80a1113c
COMMIT_SHA=c67d3f0ebb9fdcde61ea508b933a56d0c5da3b95695cd9fc19f70310bdfb211f
SETTINGS_CORE_SHA=b05339151581f11a264c633331ff9b7aba1543fc706d73b5338db8d994b398e3
SETTINGS_COMMIT_SHA=b57eaa9ad7c02a447bac1deccb5f4845ec95254a7a61311ad1017015c7d421cc
OLD_SETTINGS_HOOK=c1133dd218394f442fa87e94bc95fc48c0ad0cb9d098fa399b50172db342e502
fail() { echo "$1"; exit 1; }
sha() { sha256sum "$1" 2>/dev/null | cut -d ' ' -f 1; }

# WatchHide writes injected.marker after a successful injection ("pid=<pid> ...").
# A marker for the live Launcher PID and not older than hook.js proves this Hook is live.
loaded() {
    [ -n "$1" ] || return 1
    m=$(cat "$BASE/injected.marker" 2>/dev/null || true)
    case "$m" in "pid=$1 "*) ;; *) return 1;; esac
    [ "$(stat -c %Y "$BASE/injected.marker" 2>/dev/null || echo 0)" -ge "$(stat -c %Y "$BASE/hook.js" 2>/dev/null || echo 2147483647)" ]
}

host_status() {
    if [ "$kind" != "$V11" ] && [ "$kind" != "$V12" ] && [ "$kind" != "$V13" ] && [ "$kind" != "$V14" ]; then echo available; return 0; fi
    p=$(pidof "$LAUNCHER" 2>/dev/null || true)
    case "$p" in ''|*[!0-9]*) echo installed; return 0;; esac
    if loaded "$p"; then echo ready; else echo installed; fi
}

# Read-only: no backup, no temp file, no whitelist write.
keep_state() {
    f="$SYS"
    [ -f "$f" ] && [ -r "$f" ] || { echo unavailable; return 0; }
    grep -q '<process_switch_list>' "$f" 2>/dev/null &&
        grep -q '</process_switch_list>' "$f" 2>/dev/null ||
        { echo unavailable; return 0; }
    if grep -Fq "<allow_process>$PKG</allow_process>" "$f" 2>/dev/null; then
        echo present
    else
        echo missing
    fi
}

# Explicit write. Keep every original entry and the file's mode/owner; back up once.
# Android reads this list only at boot, so a new entry needs one watch restart.
keepalive() {
    f="$SYS"
    [ -f "$f" ] && [ -r "$f" ] || { echo unavailable; return 0; }
    if grep -Fq "<allow_process>$PKG</allow_process>" "$f" 2>/dev/null; then
        echo present
        return 0
    fi
    grep -q '<process_switch_list>' "$f" 2>/dev/null &&
        grep -q '</process_switch_list>' "$f" 2>/dev/null ||
        { echo unavailable; return 0; }
    backup="$BASE/sys_process_switch_list.before-owornate.xml"
    if [ ! -e "$backup" ]; then
        cp -p "$f" "$backup" 2>/dev/null || { echo unavailable; return 0; }
    fi
    tmp="$BASE/sys_process_switch_list.owornate-new"
    before=$(grep -c '<allow_process>' "$f" 2>/dev/null || true)
    grep -v '</process_switch_list>' "$f" 2>/dev/null >"$tmp" || {
        rm -f "$tmp"; echo unavailable; return 0
    }
    printf '  <allow_process>%s</allow_process>\n</process_switch_list>\n' "$PKG" >>"$tmp" 2>/dev/null || {
        rm -f "$tmp"; echo unavailable; return 0
    }
    after=$(grep -c '<allow_process>' "$tmp" 2>/dev/null || true)
    [ "$after" = "$((before + 1))" ] || { rm -f "$tmp"; echo unavailable; return 0; }
    cat "$tmp" >"$f" 2>/dev/null || { rm -f "$tmp"; echo unavailable; return 0; }
    rm -f "$tmp"
    grep -Fq "<allow_process>$PKG</allow_process>" "$f" 2>/dev/null || {
        echo unavailable; return 0
    }
    echo added
}

install_shared() {
    capture_only=${1:-0}
    if [ "$kind" = "$V14" ]; then
        # Migrated environment: already running v14; confirm it, never go back to v13.
        [ "$(host_status)" = ready ] || fail START_UNCONFIRMED
        if [ "$capture_only" = 1 ]; then
            settings put system codex_capture_enabled 1 || fail CAPTURE_SETTING_FAILED
            keep=$(keep_state)
        else keep=$(keepalive); fi
        case "$keep" in present|added|missing|unavailable) ;; *) keep=unavailable;; esac
        echo ready
        echo "$keep"
        exit 0
    fi
    [ "$(sha "$SOURCE/WatchHide-Launcher-Hook-v13.js")" = "$V13" ] || fail PAYLOAD_INVALID
    sh "$BASE/watchhide-bootstrap.sh" status | grep -q '^supervisor_pid=[0-9][0-9]*$' || fail SUPERVISOR_REQUIRED
    p=$(pidof "$LAUNCHER" 2>/dev/null || true)
    case "$p" in ''|*[!0-9]*) fail LAUNCHER_UNAVAILABLE;; esac
    actual=$(tr '\000' ' ' <"/proc/$p/cmdline")
    set -- $actual
    [ "$#" = 1 ] && [ "$1" = "$LAUNCHER" ] || fail LAUNCHER_IDENTITY
    if [ "$(sha "$BASE/hook.js")" != "$V13" ]; then
        backup="$BASE/hook-before-v13.js"
        if [ ! -e "$backup" ]; then cp -p "$BASE/hook.js" "$backup"; fi
        cp "$SOURCE/WatchHide-Launcher-Hook-v13.js" "$BASE/hook.js.widgets-new"
        [ "$(sha "$BASE/hook.js.widgets-new")" = "$V13" ] || {
            rm -f "$BASE/hook.js.widgets-new"; fail PAYLOAD_INVALID
        }
        chmod 644 "$BASE/hook.js.widgets-new"
        chown 0:0 "$BASE/hook.js.widgets-new"
        mv "$BASE/hook.js.widgets-new" "$BASE/hook.js"
    fi
    kill -9 "$p" || fail RESTART_FAILED
    # The background Launcher is not restarted until HOME is requested on A.92.
    am start -a android.intent.action.MAIN -c android.intent.category.HOME -p "$LAUNCHER" >/dev/null 2>&1 || true
    n=0
    while [ "$n" -lt 15 ]; do
        sleep 1
        now=$(pidof "$LAUNCHER" 2>/dev/null || true)
        if [ -n "$now" ] && [ "$now" != "$p" ] && loaded "$now"; then
            if [ "$capture_only" = 1 ]; then
                settings put system codex_capture_enabled 1 || fail CAPTURE_SETTING_FAILED
                keep=$(keep_state)
            else keep=$(keepalive); fi
            case "$keep" in present|added|missing|unavailable) ;; *) keep=unavailable;; esac
            echo ready
            echo "$keep"
            exit 0
        fi
        n=$((n + 1))
    done
    fail START_UNCONFIRMED
}

# ---- v14 environment: app-v1 resident components -------------------------------------------
OW=$BASE/owornate
MONET_SRC=/data/user/0/dev.codex.watchworkshop/files/monet
RUNTIME_JSON=/data/user_de/0/$LAUNCHER/files/watchworkshop-runtime.json
SETTINGS_PKG=com.android.settings
SYSTEMUI_PKG=com.heytap.wearable.systemui
QQ=$BASE/qq
QQ_HOOK=$QQ/hook.js
QQ_BASE=$QQ/hook.base.js
QQ_BASE_SHA_FILE=$QQ/base.sha256
QQ_BASE_SOURCE=/data/user/0/dev.codex.watchworkshop/files/shared-qq/qq-hook.js
UIMARK=/data/user_de/0/$SYSTEMUI_PKG/files/watchworkshop-systemui.json
SYSTEMUI_RECEIPT=$OW/systemui.sha256
SYSTEMUI_CORE_SHA=03ecd0a10b433a5d8a90a8939d24c587adf1d28ebb00ac92e747e60b1c5e4625
SYSTEMUI_COMMIT_SHA=bb12a5ef0b3c2aa39898dba7462388975dc0e2903b082b8ca7c2aa4c3c211cf5
QQ_BASE_KNOWN=a7670883f53fd663c23b869194e398b1c38fd8efc92302acd2d8cb810fded5fb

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
    case "$id" in monet|widgets|capture|dev.owornate.monet|dev.owornate.widgets|dev.owornate.capture|monet.disabled|widgets.disabled|capture.disabled) return 1;; esac
    return 0
}
# hook.js is exactly v14, or v14 followed by the composite recorded in composite.sha256.
is_v14() {
    local h
    h=$(sha "$BASE/hook.js")
    [ "$h" = "$V14" ] && return 0
    [ -f "$OW/composite.sha256" ] && [ "$h" = "$(cat "$OW/composite.sha256" 2>/dev/null)" ] &&
        [ "$(head -c $V14_LEN "$BASE/hook.js" | sha256sum | cut -d ' ' -f 1)" = "$V14" ]
}
ow_ids() {
    local d
    for d in "$OW"/modules/*; do
        [ -f "$d/installed" ] && printf '%s\n' "${d##*/}"
    done | LC_ALL=C sort
}
ow_wrap() {
    printf "Java.perform(function(){globalThis.%s.register('%s',function(plugin){\n" "$1" "$2" || return 1
    cat "$3" || return 1
    printf '\n;\n});});\n' || return 1
}
ow_systemui_wrap() {
    printf "Java.perform(function(){globalThis.__watchWorkshopSystemUI.register('%s',function(plugin){\n" "$1" || return 1
    cat "$2" || return 1
    printf '\n;\n});});\n' || return 1
}
settings_ids() {
    local d
    for d in "$OW"/modules/*; do
        [ -f "$d/installed" ] && [ -f "$OW/payloads/${d##*/}/settings.js" ] && printf '%s\n' "${d##*/}"
    done | LC_ALL=C sort
}
launcher_ids() {
    local d
    for d in "$OW"/modules/*; do
        [ -f "$d/installed" ] && [ -f "$OW/payloads/${d##*/}/hook.js" ] && printf '%s\n' "${d##*/}"
    done | LC_ALL=C sort
}
systemui_ids() {
    local d
    for d in "$OW"/modules/*; do
        [ -f "$d/installed" ] && [ -f "$OW/payloads/${d##*/}/systemui.js" ] && printf '%s\n' "${d##*/}"
    done | LC_ALL=C sort
}
systemui_base_ready() {
    local actual receipt
    mkdir -p "$QQ" || return 1
    if [ -e "$QQ_BASE" ] || [ -e "$QQ_BASE_SHA_FILE" ]; then
        [ -f "$QQ_BASE" ] && [ ! -L "$QQ_BASE" ] && [ -f "$QQ_BASE_SHA_FILE" ] && [ ! -L "$QQ_BASE_SHA_FILE" ] || return 1
        actual=$(sha "$QQ_BASE")
        receipt=$(cat "$QQ_BASE_SHA_FILE" 2>/dev/null)
        [ -n "$actual" ] && [ "$actual" = "$receipt" ]
        return
    fi
    [ -f "$QQ_HOOK" ] && [ ! -L "$QQ_HOOK" ] && [ "$(sha "$QQ_HOOK")" = "$QQ_BASE_KNOWN" ] || return 1
    cp "$QQ_HOOK" "$QQ_BASE.new" || return 1
    printf '%s\n' "$(sha "$QQ_BASE.new")" >"$QQ_BASE_SHA_FILE.new" || return 1
    chmod 644 "$QQ_BASE.new" "$QQ_BASE_SHA_FILE.new" || return 1
    mv -f "$QQ_BASE.new" "$QQ_BASE" || return 1
    mv -f "$QQ_BASE_SHA_FILE.new" "$QQ_BASE_SHA_FILE"
}
ow_launcher() {
    local id
    cat "$SOURCE/WatchHide-Launcher-Hook-v14.js" || return 1
    printf '\n;\n'
    cat "$MONET_SRC/runtime-core.js" || return 1
    printf '\n;\n'
    for id in $(launcher_ids); do
        ow_wrap __watchWorkshop "$id" "$OW/payloads/$id/hook.js" || return 1
        printf '\n;\n'
    done
    cat "$MONET_SRC/runtime-commit.js"
}
ow_settings() {
    local id
    cat "$MONET_SRC/settings-core.js" || return 1
    printf '\n;\n'
    for id in $(settings_ids); do
        ow_wrap __watchWorkshopSettings "$id" "$OW/payloads/$id/settings.js" || return 1
        printf '\n;\n'
    done
    cat "$MONET_SRC/settings-commit.js"
}
ow_systemui() {
    local id ids
    systemui_base_ready || return 1
    cat "$QQ_BASE" || return 1
    ids=$(systemui_ids)
    [ -n "$ids" ] || return 0
    printf '\n;\n'
    cat "$MONET_SRC/systemui-core.js" || return 1
    printf '\n;\n'
    for id in $ids; do
        ow_systemui_wrap "$id" "$OW/payloads/$id/systemui.js" || return 1
        printf '\n;\n'
    done
    cat "$MONET_SRC/systemui-commit.js"
}
ow_sources_ok() {
    [ "$(sha "$SOURCE/WatchHide-Launcher-Hook-v14.js")" = "$V14" ] &&
    [ "$(sha "$MONET_SRC/runtime-core.js")" = "$CORE_SHA" ] &&
    [ "$(sha "$MONET_SRC/runtime-commit.js")" = "$COMMIT_SHA" ] &&
    [ "$(sha "$MONET_SRC/settings-core.js")" = "$SETTINGS_CORE_SHA" ] &&
    [ "$(sha "$MONET_SRC/settings-commit.js")" = "$SETTINGS_COMMIT_SHA" ] &&
    [ "$(sha "$MONET_SRC/systemui-core.js")" = "$SYSTEMUI_CORE_SHA" ] &&
    [ "$(sha "$MONET_SRC/systemui-commit.js")" = "$SYSTEMUI_COMMIT_SHA" ]
}
ow_masks() {
    local id v l='{' s='{' u='{' sl= ss= us=
    for id in $(ow_ids); do
        v=true; [ ! -f "$OW/modules/$id/disabled" ] || v=false
        if [ -f "$OW/payloads/$id/hook.js" ]; then l="$l$sl\"$id\":$v"; sl=,; fi
        if [ -f "$OW/payloads/$id/settings.js" ]; then s="$s$ss\"$id\":$v"; ss=,; fi
        if [ -f "$OW/payloads/$id/systemui.js" ]; then u="$u$us\"$id\":$v"; us=,; fi
    done
    OW_LMASK="$l}"; OW_SMASK="$s}"; OW_UMASK="$u}"
}
launcher_pid() {
    local p actual
    p=$(pidof "$LAUNCHER" 2>/dev/null || true)
    case "$p" in ''|*[!0-9]*) fail LAUNCHER_UNAVAILABLE;; esac
    actual=$(tr '\000' ' ' <"/proc/$p/cmdline")
    set -- $actual
    [ "$#" = 1 ] && [ "$1" = "$LAUNCHER" ] || fail LAUNCHER_IDENTITY
    LPID=$p
}
runtime_ok() {
    local m
    m=$(cat "$RUNTIME_JSON" 2>/dev/null || true)
    case "$m" in *'"pid":'"$1"[,}]*) ;; *) return 1;; esac
    case "$m" in *'"error":""'*) ;; *) return 1;; esac
}
reload_launcher_wait() {
    local old n now
    launcher_pid; old=$LPID
    kill -9 "$old" || fail RESTART_FAILED
    am start -a android.intent.action.MAIN -c android.intent.category.HOME -p "$LAUNCHER" >/dev/null 2>&1 || true
    n=0
    while [ "$n" -lt 40 ]; do
        sleep 1
        now=$(pidof "$LAUNCHER" 2>/dev/null || true)
        # Disabling only needs the new process injected; enabling also needs the runtime marker.
        if [ -n "$now" ] && [ "$now" != "$old" ] && loaded "$now" && { [ "${OW_STRICT:-1}" = 0 ] || runtime_ok "$now"; }; then return 0; fi
        n=$((n + 1))
    done
    fail START_UNCONFIRMED
}
restart_settings() {
    local p actual
    p=$(pidof "$SETTINGS_PKG" 2>/dev/null || true)
    case "$p" in ''|*[!0-9]*) return 0;; esac
    actual=$(tr '\000' ' ' <"/proc/$p/cmdline" 2>/dev/null)
    set -- $actual
    [ "$#" = 1 ] && [ "$1" = "$SETTINGS_PKG" ] || return 0
    kill -9 "$p" 2>/dev/null || true
}
systemui_live() {
    local p actual id value
    p=$(pidof "$SYSTEMUI_PKG" 2>/dev/null || true)
    case "$p" in ''|*[!0-9]*) return 1;; esac
    actual=$(tr '\000' ' ' <"/proc/$p/cmdline" 2>/dev/null)
    set -- $actual
    [ "$#" = 1 ] && [ "$1" = "$SYSTEMUI_PKG" ] || return 1
    case "$(cat "$UIMARK" 2>/dev/null || true)" in
        *'"version":1'*'"pid":'"$p"[,}]*'"error":""'*) :;;
        *) return 1;;
    esac
    for id in $(systemui_ids); do
        value=true; [ ! -f "$OW/modules/$id/disabled" ] || value=false
        grep -Fq '"'"$id"'":'"$value" "$UIMARK" 2>/dev/null || return 1
    done
}
systemui_composite_ok() {
    local length receipt
    systemui_base_ready || return 1
    [ -f "$SYSTEMUI_RECEIPT" ] && [ "$(sha "$QQ_HOOK")" = "$(cat "$SYSTEMUI_RECEIPT" 2>/dev/null)" ] || return 1
    length=$(wc -c <"$QQ_BASE" 2>/dev/null || echo 0)
    case "$length" in ''|*[!0-9]*) return 1;; esac
    receipt=$(cat "$QQ_BASE_SHA_FILE" 2>/dev/null)
    [ "$(head -c "$length" "$QQ_HOOK" 2>/dev/null | sha256sum | cut -d ' ' -f 1)" = "$receipt" ]
}
restart_systemui_wait() {
    local old now n ids
    old=$(pidof "$SYSTEMUI_PKG" 2>/dev/null || true)
    case "$old" in ''|*[!0-9]*) return 0;; esac
    kill -9 "$old" 2>/dev/null || true
    ids=$(systemui_ids)
    n=0
    while [ "$n" -lt 30 ]; do
        sleep 1
        now=$(pidof "$SYSTEMUI_PKG" 2>/dev/null || true)
        if [ -n "$now" ] && [ "$now" != "$old" ]; then
            if [ -z "$ids" ] || systemui_live; then return 0; fi
        fi
        n=$((n + 1))
    done
    fail START_UNCONFIRMED
}
# Rebuild both composites from the recorded modules; reload only what actually changed.
ow_apply() {
    local before_l before_s before_u mask_l mask_s mask_u changed_l=0 changed_s=0 changed_u=0 new ids
    ow_sources_ok || fail PAYLOAD_INVALID
    before_l=$(sha "$BASE/hook.js"); before_s=$(sha "$BASE/settings/hook.js"); before_u=$(sha "$QQ_HOOK")
    mask_l=$(settings get system owornate_launcher_plugins 2>/dev/null)
    mask_s=$(settings get system owornate_settings_plugins 2>/dev/null)
    mask_u=$(settings get system owornate_systemui_plugins 2>/dev/null)
    ow_masks
    mkdir -p "$OW" "$BASE/settings" || fail WRITE_FAILED
    ow_launcher >"$BASE/hook.js.owornate-new" || { rm -f "$BASE/hook.js.owornate-new"; fail WRITE_FAILED; }
    ow_settings >"$BASE/settings/hook.js.owornate-new" || { rm -f "$BASE/settings/hook.js.owornate-new"; fail WRITE_FAILED; }
    chmod 644 "$BASE/hook.js.owornate-new" "$BASE/settings/hook.js.owornate-new"
    chown 0:0 "$BASE/hook.js.owornate-new" "$BASE/settings/hook.js.owornate-new" 2>/dev/null || true
    new=$(sha "$BASE/hook.js.owornate-new")
    [ -n "$new" ] || fail WRITE_FAILED
    # Files are replaced only when their bytes change: a new mtime would make the running
    # Launcher look not-yet-injected. The receipt goes first so a crash in between still
    # leaves a hook the next run recognizes.
    if [ "$new" = "$before_l" ] && [ -f "$OW/composite.sha256" ]; then rm -f "$BASE/hook.js.owornate-new"
    else
        printf '%s\n' "$new" >"$OW/composite.sha256"
        mv -f "$BASE/hook.js.owornate-new" "$BASE/hook.js" || fail WRITE_FAILED
    fi
    new=$(sha "$BASE/settings/hook.js.owornate-new")
    if [ "$new" = "$before_s" ] && [ -f "$OW/settings.sha256" ]; then rm -f "$BASE/settings/hook.js.owornate-new"
    else
        printf '%s\n' "$new" >"$OW/settings.sha256"
        mv -f "$BASE/settings/hook.js.owornate-new" "$BASE/settings/hook.js" || fail WRITE_FAILED
    fi
    ids=$(systemui_ids)
    if [ -n "$ids" ] || [ -e "$QQ_BASE" ] || [ -e "$SYSTEMUI_RECEIPT" ]; then
        mkdir -p "$QQ" || fail WRITE_FAILED
        ow_systemui >"$QQ_HOOK.owornate-new" || { rm -f "$QQ_HOOK.owornate-new"; fail WRITE_FAILED; }
        chmod 644 "$QQ_HOOK.owornate-new" || fail WRITE_FAILED
        chown 0:0 "$QQ_HOOK.owornate-new" 2>/dev/null || true
        new=$(sha "$QQ_HOOK.owornate-new")
        [ -n "$new" ] || fail WRITE_FAILED
        if [ "$new" = "$before_u" ] && { [ -n "$ids" ] && [ -f "$SYSTEMUI_RECEIPT" ] || [ -z "$ids" ] && [ ! -e "$SYSTEMUI_RECEIPT" ]; }; then
            rm -f "$QQ_HOOK.owornate-new"
        else
            if [ -n "$ids" ]; then printf '%s\n' "$new" >"$SYSTEMUI_RECEIPT" || fail WRITE_FAILED
            else rm -f "$SYSTEMUI_RECEIPT"; fi
            mv -f "$QQ_HOOK.owornate-new" "$QQ_HOOK" || fail WRITE_FAILED
        fi
        [ -n "$ids" ] || rm -f "$UIMARK"
    fi
    settings put system owornate_launcher_plugins "$OW_LMASK" || fail SETTING_FAILED
    settings put system owornate_settings_plugins "$OW_SMASK" || fail SETTING_FAILED
    settings put system owornate_systemui_plugins "$OW_UMASK" || fail SETTING_FAILED
    [ "$(sha "$BASE/hook.js")" = "$before_l" ] && [ "$mask_l" = "$OW_LMASK" ] || changed_l=1
    [ "$(sha "$BASE/settings/hook.js")" = "$before_s" ] && [ "$mask_s" = "$OW_SMASK" ] || changed_s=1
    [ "$(sha "$QQ_HOOK")" = "$before_u" ] && [ "$mask_u" = "$OW_UMASK" ] || changed_u=1
    # Forced reload when requested (migration) or whenever the Launcher side changed.
    if [ "$changed_l" = 1 ] || [ "${OW_FORCE:-0}" = 1 ]; then reload_launcher_wait; fi
    if [ "$changed_s" = 1 ] || [ "${OW_FORCE:-0}" = 1 ]; then restart_settings; fi
    if [ "$changed_u" = 1 ]; then restart_systemui_wait; fi
}
ow_status() {
    local id=$1 p
    [ -f "$OW/modules/$id/installed" ] &&
      { [ -f "$OW/payloads/$id/hook.js" ] || [ -f "$OW/payloads/$id/settings.js" ] || [ -f "$OW/payloads/$id/systemui.js" ]; } || { echo available; return 0; }
    [ ! -f "$OW/modules/$id/disabled" ] || { echo disabled; return 0; }
    if [ -f "$OW/payloads/$id/hook.js" ]; then
        p=$(pidof "$LAUNCHER" 2>/dev/null || true)
        case "$p" in ''|*[!0-9]*) echo installed; return 0;; esac
        loaded "$p" && runtime_ok "$p" && grep -Fq '"'"$id"'":true' "$RUNTIME_JSON" 2>/dev/null || { echo installed; return 0; }
    fi
    if [ -f "$OW/payloads/$id/settings.js" ] && pidof "$SETTINGS_PKG" >/dev/null 2>&1 &&
       ! grep -Fq '"'"$id"'":true' /data/user_de/0/$SETTINGS_PKG/files/watchworkshop-settings.json 2>/dev/null; then
        echo installed; return 0
    fi
    if [ -f "$OW/payloads/$id/systemui.js" ] && { ! systemui_composite_ok || ! systemui_live; }; then echo installed; return 0; fi
    echo ready
}
ow_fresh() {
    local id=$1 src kind
    [ -f "$OW/modules/$id/installed" ] || { echo stale; return 0; }
    for kind in hook settings systemui; do
        src="$MONET_SRC/plugins/$id/$kind.js"
        if [ -f "$src" ]; then
            [ "$(sha "$src")" = "$(cat "$OW/payloads/$id/$kind.sha256" 2>/dev/null)" ] || { echo stale; return 0; }
        elif [ -e "$OW/payloads/$id/$kind.js" ]; then echo stale; return 0; fi
    done
    echo fresh
}
ow_stage() {
    local id=$1 dest src kind found=0
    dest="$OW/payloads/$id"
    mkdir -p "$dest" "$OW/modules/$id" || fail WRITE_FAILED
    for kind in hook settings systemui; do
        src="$MONET_SRC/plugins/$id/$kind.js"
        if [ -f "$src" ]; then
            [ -s "$src" ] && [ ! -L "$src" ] || fail "PLUGIN_INVALID:$id"
            cp "$src" "$dest/$kind.js" || fail COPY_FAILED
            printf '%s\n' "$(sha "$dest/$kind.js")" >"$dest/$kind.sha256" || fail WRITE_FAILED
            found=1
        else
            rm -f "$dest/$kind.js" "$dest/$kind.sha256"
        fi
    done
    [ "$found" = 1 ] || fail "PLUGIN_REQUIRED:$id"
    touch "$OW/modules/$id/installed"
}
plugin_kind() {
    local h
    if is_v14; then echo shared; return 0; fi
    h=$(sha "$BASE/hook.js")
    case "$h" in "$V13"|"$V13_INITIAL"|"$V13_CODE21"|"$V13_CODE22") echo shared-v13;; *) echo conflict;; esac
}
plugin_cmd() {
    local action=$1 id=${2:-}
    safe_id "$id" || fail INVALID_FEATURE
    case "$action" in
        kind) plugin_kind; exit 0;;
    esac
    is_v14 || fail SHARED_V13
    case "$action" in
        status) ow_status "$id";;
        fresh) ow_fresh "$id";;
        install)
            ow_stage "$id"; touch "$OW/modules/$id/disabled"; ow_apply; echo INSTALLED;;
        enable)
            [ -f "$OW/modules/$id/installed" ] || fail MODULE_NOT_INSTALLED
            rm -f "$OW/modules/$id/disabled"; ow_apply
            [ "$(ow_status "$id")" = ready ] || fail START_UNCONFIRMED
            echo ENABLED;;
        disable)
            [ -f "$OW/modules/$id/installed" ] || fail MODULE_NOT_INSTALLED
            touch "$OW/modules/$id/disabled"; OW_STRICT=0; ow_apply; OW_STRICT=1; echo DISABLED_OR_REMOVED;;
        update)
            [ -f "$OW/modules/$id/installed" ] || fail MODULE_NOT_INSTALLED
            ow_stage "$id"; ow_apply
            if [ ! -f "$OW/modules/$id/disabled" ]; then [ "$(ow_status "$id")" = ready ] || fail START_UNCONFIRMED; fi
            echo UPDATED;;
        uninstall)
            [ -f "$OW/modules/$id/installed" ] || fail MODULE_NOT_INSTALLED
            rm -rf "${OW:?}/modules/$id" "${OW:?}/payloads/$id"; OW_STRICT=0; ow_apply; OW_STRICT=1; echo DISABLED_OR_REMOVED;;
        *) fail ACTION_INVALID;;
    esac
}
restore_optional_file() {
    local saved=$1 target=$2
    if [ -f "$saved" ]; then cp -p "$saved" "$target" || return 1
    else rm -f "$target"; fi
}
# QQ integration contract: the QQ owner stages a candidate at QQ_BASE_SOURCE and calls
#   systemui-base-install <lower-case-sha256>
# This interface owns QQ_BASE/QQ_BASE_SHA_FILE and recomposes QQ_HOOK with the current
# SystemUI payloads. The existing qq child supervisor remains the only injector.
systemui_base_install() {
    local expected=$1 source=$QQ_BASE_SOURCE backup ids before_hook after_hook restored=1
    case "$expected" in ''|*[!0-9a-f]*) fail BASE_SHA_INVALID;; esac
    [ ${#expected} -eq 64 ] || fail BASE_SHA_INVALID
    [ -f "$source" ] && [ ! -L "$source" ] || fail BASE_SOURCE_INVALID
    [ "$(sha "$source")" = "$expected" ] || fail BASE_HASH_MISMATCH
    is_v14 || fail SHARED_REQUIRED
    [ ! -e "$SYSTEMUI_RECEIPT" ] || [ -e "$QQ_BASE" ] || fail BASE_STATE_INVALID
    systemui_base_ready || fail BASE_STATE_INVALID
    if [ -e "$SYSTEMUI_RECEIPT" ]; then systemui_composite_ok || fail BASE_STATE_INVALID
    else [ "$(sha "$QQ_HOOK")" = "$(cat "$QQ_BASE_SHA_FILE")" ] || fail BASE_STATE_INVALID; fi
    mkdir -p "$QQ" "$OW" || fail WRITE_FAILED
    backup="$OW/.systemui-base-before.$$"
    mkdir "$backup" || fail WRITE_FAILED
    for pair in "$QQ_BASE:base" "$QQ_BASE_SHA_FILE:base.sha256" "$QQ_HOOK:hook.js" "$SYSTEMUI_RECEIPT:systemui.sha256"; do
        [ ! -f "${pair%%:*}" ] || cp -p "${pair%%:*}" "$backup/${pair#*:}" || fail BACKUP_FAILED
    done
    before_hook=$(sha "$QQ_HOOK")
    # Catch failures from every publication step, including a base-only reload.
    if ! (
        cp "$source" "$QQ_BASE.next" || fail COPY_FAILED
        printf '%s\n' "$expected" >"$QQ_BASE_SHA_FILE.next" || fail WRITE_FAILED
        chmod 644 "$QQ_BASE.next" "$QQ_BASE_SHA_FILE.next" || fail WRITE_FAILED
        mv -f "$QQ_BASE.next" "$QQ_BASE" || fail WRITE_FAILED
        mv -f "$QQ_BASE_SHA_FILE.next" "$QQ_BASE_SHA_FILE" || fail WRITE_FAILED
        ids=$(systemui_ids)
        # Base updates own only the SystemUI composite; do not republish Launcher/Settings.
        if [ -n "$ids" ]; then ow_sources_ok || fail PAYLOAD_INVALID; fi
        ow_systemui >"$QQ_HOOK.owornate-new" || fail WRITE_FAILED
        chmod 644 "$QQ_HOOK.owornate-new" || fail WRITE_FAILED
        after_hook=$(sha "$QQ_HOOK.owornate-new")
        [ -n "$after_hook" ] || fail WRITE_FAILED
        if [ -n "$ids" ]; then printf '%s\n' "$after_hook" >"$SYSTEMUI_RECEIPT" || fail WRITE_FAILED
        else rm -f "$SYSTEMUI_RECEIPT" "$UIMARK" || fail WRITE_FAILED; fi
        if [ "$after_hook" = "$before_hook" ]; then rm -f "$QQ_HOOK.owornate-new"
        else mv -f "$QQ_HOOK.owornate-new" "$QQ_HOOK" || fail WRITE_FAILED; fi
        [ "$after_hook" = "$before_hook" ] || restart_systemui_wait
    ); then
        restore_optional_file "$backup/base" "$QQ_BASE" || restored=0
        restore_optional_file "$backup/base.sha256" "$QQ_BASE_SHA_FILE" || restored=0
        restore_optional_file "$backup/hook.js" "$QQ_HOOK" || restored=0
        restore_optional_file "$backup/systemui.sha256" "$SYSTEMUI_RECEIPT" || restored=0
        rm -f "$QQ_BASE.next" "$QQ_BASE_SHA_FILE.next" "$QQ_HOOK.owornate-new"
        # The mask was never changed. Keep recovery evidence if the old runtime cannot return.
        (restart_systemui_wait) >/dev/null 2>&1 || restored=0
        [ "$restored" = 1 ] || fail "BASE_RESTORE_UNCONFIRMED:$backup"
        rm -rf "$backup"
        fail BASE_APPLY_FAILED
    fi
    rm -rf "$backup"
    echo BASE_APPLIED
}
migrate_v14() {
    local owner state
    [ "$(sha "$BASE/hook.js")" = "$V13" ] || fail MIGRATE_PRECONDITION
    [ "$(sha "$BASE/settings/hook.js")" = "$OLD_SETTINGS_HOOK" ] || fail MIGRATE_PRECONDITION
    state=$(settings get system codex_watchhide_native 2>/dev/null)
    case "$state" in 0|null|'') ;; *) fail MIGRATE_HIDDEN;; esac
    sh "$BASE/watchhide-bootstrap.sh" status | grep -q '^supervisor_pid=[0-9][0-9]*$' || fail SUPERVISOR_REQUIRED
    ow_sources_ok || fail PAYLOAD_INVALID
    [ ! -e "$OW" ] || fail MIGRATE_PRECONDITION
    [ -e "$BASE/hook-before-v14.js" ] || cp -p "$BASE/hook.js" "$BASE/hook-before-v14.js" || fail BACKUP_FAILED
    [ -e "$BASE/settings/hook-before-v14.js" ] || cp -p "$BASE/settings/hook.js" "$BASE/settings/hook-before-v14.js" || fail BACKUP_FAILED
    [ "$(sha "$BASE/hook-before-v14.js")" = "$V13" ] || fail BACKUP_MISMATCH
    [ "$(sha "$BASE/settings/hook-before-v14.js")" = "$OLD_SETTINGS_HOOK" ] || fail BACKUP_MISMATCH
    mkdir -p "$OW/modules" "$OW/payloads" || fail WRITE_FAILED
    OW_FORCE=1
    ow_apply
    OW_FORCE=0
    echo MIGRATED
}
rollback_v13() {
    local ui_changed=0
    [ "$(sha "$BASE/hook-before-v14.js")" = "$V13" ] || fail BACKUP_MISMATCH
    [ "$(sha "$BASE/settings/hook-before-v14.js")" = "$OLD_SETTINGS_HOOK" ] || fail BACKUP_MISMATCH
    cp "$BASE/hook-before-v14.js" "$BASE/hook.js.owornate-new" && chmod 644 "$BASE/hook.js.owornate-new" &&
        chown 0:0 "$BASE/hook.js.owornate-new" 2>/dev/null; mv -f "$BASE/hook.js.owornate-new" "$BASE/hook.js" || fail WRITE_FAILED
    cp "$BASE/settings/hook-before-v14.js" "$BASE/settings/hook.js.owornate-new" && chmod 644 "$BASE/settings/hook.js.owornate-new" &&
        mv -f "$BASE/settings/hook.js.owornate-new" "$BASE/settings/hook.js" || fail WRITE_FAILED
    if [ -e "$SYSTEMUI_RECEIPT" ] || [ -e "$QQ_BASE" ]; then
        systemui_base_ready || fail BASE_STATE_INVALID
        [ "$(sha "$QQ_HOOK")" = "$(sha "$QQ_BASE")" ] || ui_changed=1
        cp "$QQ_BASE" "$QQ_HOOK.owornate-new" && chmod 644 "$QQ_HOOK.owornate-new" &&
            mv -f "$QQ_HOOK.owornate-new" "$QQ_HOOK" || fail WRITE_FAILED
    fi
    rm -rf "${OW:?}"
    settings delete system owornate_launcher_plugins >/dev/null 2>&1 || true
    settings delete system owornate_settings_plugins >/dev/null 2>&1 || true
    settings delete system owornate_systemui_plugins >/dev/null 2>&1 || true
    settings put system owornate_hide_state 0 >/dev/null 2>&1 || true
    launcher_pid; kill -9 "$LPID" || fail RESTART_FAILED
    am start -a android.intent.action.MAIN -c android.intent.category.HOME -p "$LAUNCHER" >/dev/null 2>&1 || true
    restart_settings
    rm -f "$UIMARK"
    [ "$ui_changed" = 0 ] || restart_systemui_wait
    echo ROLLED_BACK
}

[ "$(id -u)" = 0 ] || fail ROOT_REQUIRED
owModel=$(getprop ro.product.model)
owDisp=$(getprop ro.build.display.id)
{ [ "$owModel" = OW20W1 ] && [ "$owDisp" = OW20W1_11_A.92 ]; } || { [ "$owModel" = OWW211 ] && [ "$owDisp" = OWW211_11_A.142 ]; } || fail DEVICE_UNSUPPORTED
[ "${1:-}" != systemui-base-install ] || { systemui_base_install "${2:-}"; exit 0; }
# Fresh/standalone users use the APK-owned runtime. Existing shared installations
# keep their established supervisor and Hook; never inject a second runtime.
if [ ! -f "$BASE/hook.js" ]; then
    RUNTIME=/data/user/0/dev.codex.watchworkshop/files/monet/runtime-manage.sh
    [ -r "$RUNTIME" ] || fail PAYLOAD_INVALID
    BASE=/data/local/tmp/watchworkshop-runtime
    own_action() {
        result=$(sh "$RUNTIME" "$1" "$2") || fail "$result"
    }
    own_status() { sh "$RUNTIME" status "$1"; }
    case "${1:-}" in
      runtime-kind) sh "$RUNTIME" kind; exit $?;;
      status) own_status widgets; exit $?;;
      check) own_status widgets; keep_state; echo own; exit 0;;
      capture-status) own_status capture; exit $?;;
      capture-check) own_status capture; echo own; exit 0;;
      install)
        own_action install widgets
        own_action enable widgets
        own_status widgets
        keepalive
        echo own; exit 0;;
      enable|disable|uninstall|update)
        own_action "$1" widgets
        own_status widgets
        keep_state
        echo own; exit 0;;
      capture-install)
        own_action install capture
        own_action enable capture
        own_status capture
        keep_state; exit 0;;
      capture-enable|capture-disable|capture-uninstall|capture-update)
        own_action "${1#capture-}" capture
        own_status capture; exit 0;;
      keepalive|repair)
        r=$(keepalive); echo "$r"
        [ "$r" != unavailable ] || fail KEEP_UNAVAILABLE
        exit 0;;
      breeno-hide|breeno-show)
        state=$(own_status widgets) || fail "$state"
        case "$state" in ready|installed|disabled|update) ;; *) fail MODULE_NOT_INSTALLED;; esac
        value=0; [ "$1" != breeno-hide ] || value=1
        settings put system codex_qc_hide_breeno "$value" || fail SETTING_FAILED
        [ "$value" = 0 ] && echo shown || echo hidden; exit 0;;
      *) fail ACTION_INVALID;;
    esac
fi
kind=$(sha "$BASE/hook.js")
# Recognize deployed v13 revisions, but compare the actual bytes when upgrading.
case "$kind" in "$V13_INITIAL"|"$V13_CODE21"|"$V13_CODE22") kind=$V13;; esac
if [ "$kind" != "$V14" ] && is_v14; then kind=$V14; fi
case "$kind" in "$V9"|"$V10"|"$V11"|"$V12"|"$V13"|"$V14") ;; *) fail SHARED_REQUIRED;; esac
[ "$(sha /data/local/tmp/watchface-theme/theme.jar)" = "$THEME" ] || fail SHARED_REQUIRED
case "${1:-}" in
runtime-kind) echo shared; exit 0;;
plugin) plugin_cmd "${2:-}" "${3:-}"; exit 0;;
migrate) migrate_v14; exit 0;;
rollback-v13) rollback_v13; exit 0;;
uninstall|capture-uninstall) fail SHARED_RUNTIME;;
update|capture-update) install_shared 1;;
status) host_status; exit 0;;
capture-status|capture-check)
    if [ "$kind" != "$V12" ] && [ "$kind" != "$V13" ] && [ "$kind" != "$V14" ]; then echo available
    elif [ "$(host_status)" != ready ]; then echo installed
    elif [ "$(settings get system codex_capture_enabled)" = 1 ]; then echo ready
    else echo disabled; fi
    [ "$1" != capture-check ] || echo shared
    exit 0;;
capture-install) install_shared 1;;
capture-enable)
    { [ "$kind" = "$V12" ] || [ "$kind" = "$V13" ] || [ "$kind" = "$V14" ]; } && [ "$(host_status)" = ready ] || fail START_UNCONFIRMED
    settings put system codex_capture_enabled 1 || fail CAPTURE_SETTING_FAILED
    echo enabled; exit 0;;
capture-disable)
    { [ "$kind" = "$V12" ] || [ "$kind" = "$V13" ] || [ "$kind" = "$V14" ]; } || fail SHARED_REQUIRED
    settings put system codex_capture_enabled 0 || fail CAPTURE_SETTING_FAILED
    echo disabled; exit 0;;
check)
    host_status
    keep_state
    exit 0;;
keepalive)
    r=$(keepalive)
    echo "$r"
    [ "$r" != unavailable ] || exit 1
    exit 0;;
repair)
    r=$(keepalive)
    [ "$r" != unavailable ] || fail KEEP_UNAVAILABLE
    host_status
    echo "$r"
    exit 0;;
breeno-hide)
    { [ "$kind" = "$V11" ] || [ "$kind" = "$V12" ] || [ "$kind" = "$V13" ] || [ "$kind" = "$V14" ]; } || fail SHARED_REQUIRED
    settings put system codex_qc_hide_breeno 1
    echo hidden; exit 0;;
breeno-show)
    { [ "$kind" = "$V11" ] || [ "$kind" = "$V12" ] || [ "$kind" = "$V13" ] || [ "$kind" = "$V14" ]; } || fail SHARED_REQUIRED
    settings put system codex_qc_hide_breeno 0
    echo shown; exit 0;;
install) install_shared;;
*) fail ACTION_INVALID;;
esac

