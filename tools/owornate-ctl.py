#!/usr/bin/env python3
"""PC-side root ADB CLI controller for OWOrnate (CliProvider)."""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import time
import uuid
import zipfile
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

PROVIDER_URI = "content://dev.codex.watchworkshop.cli"
APP_PACKAGE = "dev.codex.watchworkshop"
MAIN_ACTIVITY = APP_PACKAGE + "/.MainActivity"
APP_DATA_DIR = "/data/user/0/" + APP_PACKAGE
INBOX_DIR = APP_DATA_DIR + "/cache/cli-inbox"
MAX_OWO_BYTES = 2 * 1024 * 1024
DEFAULT_TIMEOUT = 90
WAKE_POLL_INTERVAL = 0.25
WAKE_MAX_ATTEMPTS = 20
WAKE_SETTLE_SECONDS = 0.25
START_RECHECK_DELAY = 4.0
PROVIDER_MISSING_MARKER = "Could not find provider"
START_UNCONFIRMED_MARKER = "START_UNCONFIRMED"
PAYLOAD_RE = re.compile(r"\bpayload=([A-Za-z0-9+/=]+)")
SEED_RE = re.compile(r"^#(?:[0-9a-fA-F]{6}|[Ff]{2}[0-9a-fA-F]{6})$")

Runner = Callable[[List[str], int], Tuple[int, str, str]]
Sleeper = Callable[[float], None]


class CliCtlError(RuntimeError):
    """Error raised when preflight, ADB transport, or remote dispatch fails."""

    def __init__(self, message: str, code: str = "CLI_ERROR") -> None:
        super().__init__(message)
        self.code = code


def default_runner(cmd: List[str], timeout: int) -> Tuple[int, str, str]:
    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )
    return proc.returncode, proc.stdout, proc.stderr


def resolve_adb(explicit_adb: Optional[str]) -> str:
    candidate = explicit_adb or os.environ.get("OWORNATE_ADB") or shutil.which("adb")
    if not candidate:
        raise CliCtlError("找不到 adb，请通过 --adb 或 OWORNATE_ADB 指定路径", "ADB_NOT_FOUND")
    return candidate


def adb_cmd(adb_bin: str, serial: Optional[str], *args: str) -> List[str]:
    cmd = [adb_bin]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    return cmd


def encode_payload(data: Optional[Dict[str, Any]]) -> str:
    body = json.dumps(data if data is not None else {}, ensure_ascii=False, separators=(",", ":"))
    return base64.b64encode(body.encode("utf-8")).decode("ascii")


def build_content_call_args(method: str, payload: Optional[Dict[str, Any]] = None) -> List[str]:
    encoded = encode_payload(payload)
    return [
        "shell",
        "content",
        "call",
        "--uri",
        PROVIDER_URI,
        "--method",
        method,
        "--extra",
        f"payload:s:{encoded}",
    ]


def build_inbox_shell(tmp_remote: str, inbox_file: str) -> str:
    target = f"{INBOX_DIR}/{inbox_file}"
    return (
        f"owner=$(stat -c '%u:%g' '{APP_DATA_DIR}') || exit 1; "
        f"[ -n \"$owner\" ] || exit 1; "
        f"mkdir -p '{INBOX_DIR}' && "
        f"chmod 700 '{INBOX_DIR}' && "
        f"chown \"$owner\" '{INBOX_DIR}' && "
        f"mv -f '{tmp_remote}' '{target}' && "
        f"chmod 600 '{target}' && "
        f"chown \"$owner\" '{target}'"
    )


def parse_bundle_output(stdout: str, stderr: str = "") -> Dict[str, Any]:
    match = PAYLOAD_RE.search(stdout or "")
    if not match:
        detail = "\n".join(part for part in ((stdout or "").strip(), (stderr or "").strip()) if part)
        raise CliCtlError(
            "无法解析 CliProvider 返回的 payload（请确认管理器版本 >= rc38 且 /system/bin/content 可用）"
            + (f": {detail}" if detail else ""),
            "INVALID_BUNDLE",
        )
    raw_b64 = match.group(1)
    try:
        decoded = base64.b64decode(raw_b64, validate=True).decode("utf-8")
        obj = json.loads(decoded)
    except Exception as exc:
        raise CliCtlError(f"CliProvider 返回的 payload 解码失败: {exc}", "INVALID_PAYLOAD") from exc
    if not isinstance(obj, dict):
        raise CliCtlError("CliProvider 返回的 JSON 顶层不是对象", "INVALID_PAYLOAD")
    return obj


def require_root_adb(
    runner: Runner, adb_bin: str, serial: Optional[str], timeout: int
) -> None:
    rc, out, err = runner(adb_cmd(adb_bin, serial, "shell", "id", "-u"), timeout)
    if rc != 0:
        detail = (err or out or "").strip()
        raise CliCtlError(f"ADB root 预检失败（rc={rc}）: {detail}", "ADB_FAILED")
    uid = (out or "").strip()
    if uid != "0":
        raise CliCtlError(f"需要 root ADB（当前 id -u={uid!r}），请先执行 adb root", "ROOT_REQUIRED")


def is_app_running(
    runner: Runner, adb_bin: str, serial: Optional[str], timeout: int
) -> bool:
    rc, out, _ = runner(adb_cmd(adb_bin, serial, "shell", "pidof", APP_PACKAGE), timeout)
    if rc != 0:
        return False
    tokens = (out or "").strip().split()
    return bool(tokens) and tokens[0].isdigit()


def ensure_app_running(
    runner: Runner,
    adb_bin: str,
    serial: Optional[str],
    timeout: int,
    *,
    force_start: bool = False,
    sleeper: Sleeper = time.sleep,
) -> bool:
    if not force_start and is_app_running(runner, adb_bin, serial, timeout):
        return False
    rc, out, err = runner(
        adb_cmd(
            adb_bin,
            serial,
            "shell",
            "am",
            "start",
            "--activity-no-animation",
            "-n",
            MAIN_ACTIVITY,
        ),
        timeout,
    )
    if rc != 0:
        detail = (err or out or "").strip()
        raise CliCtlError(f"冷态拉起管理器失败（rc={rc}）: {detail}", "WAKE_FAILED")
    for _ in range(WAKE_MAX_ATTEMPTS):
        if is_app_running(runner, adb_bin, serial, timeout):
            sleeper(WAKE_SETTLE_SECONDS)
            try:
                runner(adb_cmd(adb_bin, serial, "shell", "input", "keyevent", "3"), timeout)
            except Exception:
                pass
            return True
        sleeper(WAKE_POLL_INTERVAL)
    raise CliCtlError(
        "管理器进程未能冷启动，请在手表上打开一次 OWOrnate 后重试",
        "WAKE_FAILED",
    )


def call_provider(
    runner: Runner,
    adb_bin: str,
    serial: Optional[str],
    timeout: int,
    method: str,
    payload: Optional[Dict[str, Any]] = None,
    *,
    allow_wake_retry: bool = True,
    sleeper: Sleeper = time.sleep,
) -> Dict[str, Any]:
    args = build_content_call_args(method, payload)
    rc, out, err = runner(adb_cmd(adb_bin, serial, *args), timeout)
    combined = "\n".join(part for part in (out, err) if part)
    if allow_wake_retry and PROVIDER_MISSING_MARKER in combined:
        ensure_app_running(runner, adb_bin, serial, timeout, force_start=True, sleeper=sleeper)
        return call_provider(
            runner,
            adb_bin,
            serial,
            timeout,
            method,
            payload,
            allow_wake_retry=False,
            sleeper=sleeper,
        )
    if rc != 0:
        detail = (err or out or "").strip()
        raise CliCtlError(f"ADB content call 执行失败（rc={rc}）: {detail}", "ADB_FAILED")
    return parse_bundle_output(out, err)


def peek_package_manifest(pkg_path: Path) -> Optional[Tuple[str, int]]:
    try:
        with zipfile.ZipFile(pkg_path, "r") as zf:
            raw = zf.read("plugin.json")
        obj = json.loads(raw.decode("utf-8"))
        if not isinstance(obj, dict):
            return None
        plugin_id = obj.get("id")
        version_code = obj.get("versionCode")
        if (
            isinstance(plugin_id, str)
            and plugin_id
            and isinstance(version_code, int)
            and not isinstance(version_code, bool)
        ):
            return plugin_id, version_code
    except Exception:
        return None
    return None


def is_start_unconfirmed(resp: Dict[str, Any]) -> bool:
    return (not resp.get("ok")) and (START_UNCONFIRMED_MARKER in str(resp.get("error", "")))


def recheck_after_start_unconfirmed(
    runner: Runner,
    adb_bin: str,
    serial: Optional[str],
    timeout: int,
    plugin_id: str,
    expected_version_code: Optional[int],
    original_resp: Dict[str, Any],
    *,
    allow_wake_retry: bool,
    sleeper: Sleeper = time.sleep,
) -> Dict[str, Any]:
    sleeper(START_RECHECK_DELAY)
    try:
        check_resp = call_provider(
            runner,
            adb_bin,
            serial,
            timeout,
            "status",
            {"id": plugin_id},
            allow_wake_retry=allow_wake_retry,
            sleeper=sleeper,
        )
    except Exception as exc:
        return {
            "protocol": 1,
            "ok": False,
            "code": original_resp.get("code", "FAILED"),
            "error": (
                f"部署返回 START_UNCONFIRMED，延迟复核失败（{exc}）；"
                f"请稍候执行 owornate-ctl.py status {plugin_id} 或检查 watchworkshop-runtime.json"
            ),
            "recheckError": str(exc),
        }

    if check_resp.get("ok"):
        st = check_resp.get("data", {}) if isinstance(check_resp.get("data"), dict) else {}
        version_ok = (
            expected_version_code is None
            or st.get("versionCode") == expected_version_code
        )
        if st.get("kind") == "ready" and version_ok:
            return {
                "protocol": 1,
                "ok": True,
                "data": {
                    "id": plugin_id,
                    "versionName": st.get("versionName", ""),
                    "versionCode": st.get("versionCode"),
                    "recheckedAfterStartUnconfirmed": True,
                    "note": "Launcher 重启耗时较长，延迟复核确认插件已就绪（ready）",
                    "status": st,
                },
            }
        state_desc = st.get("kind") or st.get("message") or "unknown"
        return {
            "protocol": 1,
            "ok": False,
            "code": original_resp.get("code", "FAILED"),
            "error": (
                f"部署返回 START_UNCONFIRMED，延迟复核仍未就绪（当前状态: {state_desc}）；"
                f"请稍候执行 owornate-ctl.py status {plugin_id} 或检查 watchworkshop-runtime.json"
            ),
            "recheck": st,
        }

    err_desc = check_resp.get("error") or check_resp.get("code") or "status_failed"
    return {
        "protocol": 1,
        "ok": False,
        "code": original_resp.get("code", "FAILED"),
        "error": (
            f"部署返回 START_UNCONFIRMED，延迟复核仍未就绪（当前状态: {err_desc}）；"
            f"请稍候执行 owornate-ctl.py status {plugin_id} 或检查 watchworkshop-runtime.json"
        ),
        "recheck": check_resp,
    }


def parse_configure_payload(ns: argparse.Namespace) -> Dict[str, Any]:
    if ns.json_data is not None:
        raw = ns.json_data
        try:
            parsed = json.loads(raw)
        except Exception as exc:
            raise CliCtlError(f"--json-data 不是有效 JSON: {exc}", "INVALID_ARGUMENT") from exc
        if not isinstance(parsed, dict):
            raise CliCtlError("--json-data 必须是 JSON 对象", "INVALID_ARGUMENT")
        return parsed
    if ns.file is not None:
        path = Path(ns.file)
        if not path.is_file():
            raise CliCtlError(f"配置文件不存在: {path}", "INVALID_ARGUMENT")
        try:
            parsed = json.loads(path.read_text(encoding="utf-8"))
        except Exception as exc:
            raise CliCtlError(f"配置文件 JSON 无法解析: {exc}", "INVALID_ARGUMENT") from exc
        if not isinstance(parsed, dict):
            raise CliCtlError("配置文件顶层必须是 JSON 对象", "INVALID_ARGUMENT")
        return parsed
    if ns.set_pairs:
        cfg: Dict[str, Any] = {}
        for item in ns.set_pairs:
            key, sep, value = item.partition("=")
            if sep != "=" or not key:
                raise CliCtlError(f"--set 格式必须为 key=value: {item}", "INVALID_ARGUMENT")
            cfg[key] = value
        return cfg
    raise CliCtlError("configure 需要 --json-data、--file 或 --set key=value", "INVALID_ARGUMENT")


def parse_bool_str(value: str) -> bool:
    lowered = value.strip().lower()
    if lowered == "true":
        return True
    if lowered == "false":
        return False
    raise argparse.ArgumentTypeError("必须为 true 或 false")


def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False, argument_default=argparse.SUPPRESS)
    common.add_argument("--adb", help="指定 adb 可执行文件路径")
    common.add_argument("-s", "--serial", help="指定目标设备序列号（透传给 adb -s）")
    common.add_argument("--json", action="store_true", help="以原始响应 JSON 输出")
    common.add_argument("--timeout", type=int, help=f"单次 ADB 命令超时秒数（默认 {DEFAULT_TIMEOUT}）")
    common.add_argument("--no-wake", action="store_true", help="禁止冷态自动拉起管理器进程")
    common.add_argument("--no-recheck", action="store_true", help="收到 START_UNCONFIRMED 时跳过延迟复核")

    parser = argparse.ArgumentParser(
        prog="owornate-ctl.py",
        description="OWOrnate 电脑端 root ADB CLI 管理工具",
    )
    parser.add_argument("--adb", default=None, help="指定 adb 可执行文件路径")
    parser.add_argument("-s", "--serial", default=None, help="指定目标设备序列号（透传给 adb -s）")
    parser.add_argument("--json", action="store_true", default=False, help="以原始响应 JSON 输出")
    parser.add_argument(
        "--timeout",
        type=int,
        default=DEFAULT_TIMEOUT,
        help=f"单次 ADB 命令超时秒数（默认 {DEFAULT_TIMEOUT}）",
    )
    parser.add_argument(
        "--no-wake",
        action="store_true",
        default=False,
        help="禁止冷态自动拉起管理器进程",
    )
    parser.add_argument(
        "--no-recheck",
        action="store_true",
        default=False,
        help="收到 START_UNCONFIRMED 时跳过延迟复核",
    )

    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("ping", parents=[common], help="检测 CliProvider 连通性与版本")

    p_list = sub.add_parser("list", parents=[common], help="列出已安装插件")
    p_list.add_argument("--live", action="store_true", default=False, help="附带实时状态检查")

    p_status = sub.add_parser("status", parents=[common], help="查询单个插件实时状态")
    p_status.add_argument("plugin_id", help="插件 ID")

    p_import = sub.add_parser("import", parents=[common], help="导入本地 .owo 插件包")
    p_import.add_argument("package_path", help="本地 .owo 文件路径")
    p_import.add_argument("--apply", action="store_true", default=False, help="导入后部署/应用")
    p_import.add_argument("--enable", action="store_true", default=False, help="导入后启用")

    for name, desc in (
        ("install", "部署 launcher-v1 插件"),
        ("enable", "启用插件"),
        ("disable", "停用插件"),
        ("update", "更新已部署的 launcher-v1 插件"),
        ("uninstall", "卸载插件"),
    ):
        p = sub.add_parser(name, parents=[common], help=desc)
        p.add_argument("plugin_id", help="插件 ID")

    p_cfg = sub.add_parser("configure", parents=[common], help="保存插件配置")
    p_cfg.add_argument("plugin_id", help="插件 ID")
    group = p_cfg.add_mutually_exclusive_group(required=True)
    group.add_argument("--json-data", dest="json_data", default=None, help="内联 JSON 对象")
    group.add_argument("--file", default=None, help="本地 JSON 配置文件路径")
    group.add_argument("--set", dest="set_pairs", action="append", default=None, help="键值对 key=value")

    p_op = sub.add_parser("operate", parents=[common], help="执行 app-v1 声明式操作")
    p_op.add_argument("plugin_id", help="插件 ID")
    p_op.add_argument("operation", help="清单声明的 operation 名")

    p_monet = sub.add_parser("monet", parents=[common], help="莫奈主题控制")
    monet_sub = p_monet.add_subparsers(dest="monet_command", required=True)

    p_ms = monet_sub.add_parser("status", parents=[common], help="读取莫奈当前状态与预览")
    p_ms.add_argument("--no-preview", action="store_true", default=False, help="不请求色板预览")

    p_mset = monet_sub.add_parser("set", parents=[common], help="设置莫奈模式/种子色/圆角")
    p_mset.add_argument("--mode", choices=("auto", "fixed", "original"), default=None)
    p_mset.add_argument("--seed", default=None, help="十六进制颜色 #RRGGBB 或 #FFRRGGBB")
    p_mset.add_argument("--corners", type=parse_bool_str, default=None, help="true 或 false")

    monet_sub.add_parser("rollback", parents=[common], help="回滚莫奈到上一次设置")

    return parser


def handle_import(
    runner: Runner,
    adb_bin: str,
    serial: Optional[str],
    timeout: int,
    ns: argparse.Namespace,
    *,
    allow_wake_retry: bool,
    sleeper: Sleeper = time.sleep,
) -> Dict[str, Any]:
    pkg_path = Path(ns.package_path)
    if not pkg_path.is_file():
        raise CliCtlError(f"插件包不存在: {pkg_path}", "INVALID_ARGUMENT")
    if pkg_path.suffix.lower() != ".owo":
        raise CliCtlError(f"插件包扩展名必须为 .owo: {pkg_path}", "INVALID_ARGUMENT")
    size = pkg_path.stat().st_size
    if size <= 0 or size > MAX_OWO_BYTES:
        raise CliCtlError(f"插件包大小须在 1B ~ 2MiB 之间（当前 {size}B）", "INVALID_ARGUMENT")

    token = str(uuid.uuid4())
    inbox_file = f"{token}.owo"
    tmp_remote = f"/data/local/tmp/owornate-cli-{inbox_file}"
    target_inbox = f"{INBOX_DIR}/{inbox_file}"
    try:
        rc, out, err = runner(
            adb_cmd(adb_bin, serial, "push", str(pkg_path), tmp_remote), timeout
        )
        if rc != 0:
            detail = (err or out or "").strip()
            raise CliCtlError(f"adb push 失败（rc={rc}）: {detail}", "ADB_FAILED")

        rc, out, err = runner(
            adb_cmd(adb_bin, serial, "shell", build_inbox_shell(tmp_remote, inbox_file)),
            timeout,
        )
        if rc != 0:
            detail = (err or out or "").strip()
            raise CliCtlError(f"投递到 cli-inbox 失败（rc={rc}）: {detail}", "ADB_FAILED")

        resp = call_provider(
            runner,
            adb_bin,
            serial,
            timeout,
            "import",
            {
                "file": inbox_file,
                "apply": bool(ns.apply),
                "enable": bool(ns.enable),
            },
            allow_wake_retry=allow_wake_retry,
            sleeper=sleeper,
        )
    finally:
        try:
            runner(
                adb_cmd(adb_bin, serial, "shell", f"rm -f '{tmp_remote}' '{target_inbox}'"),
                timeout,
            )
        except Exception:
            pass

    if ns.apply and not ns.no_recheck and is_start_unconfirmed(resp):
        manifest_info = peek_package_manifest(pkg_path)
        if manifest_info is not None:
            plugin_id, expected_version_code = manifest_info
            return recheck_after_start_unconfirmed(
                runner,
                adb_bin,
                serial,
                timeout,
                plugin_id,
                expected_version_code,
                resp,
                allow_wake_retry=allow_wake_retry,
                sleeper=sleeper,
            )
    return resp


def dispatch_command(
    ns: argparse.Namespace,
    runner: Runner,
    adb_bin: str,
    *,
    sleeper: Sleeper = time.sleep,
) -> Dict[str, Any]:
    serial: Optional[str] = ns.serial
    timeout: int = ns.timeout
    if timeout <= 0:
        raise CliCtlError("--timeout 必须为正整数", "INVALID_ARGUMENT")

    require_root_adb(runner, adb_bin, serial, timeout)
    allow_wake = not ns.no_wake
    if allow_wake:
        ensure_app_running(runner, adb_bin, serial, timeout, sleeper=sleeper)

    cmd = ns.command
    if cmd == "ping":
        return call_provider(
            runner, adb_bin, serial, timeout, "ping", {},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "list":
        return call_provider(
            runner, adb_bin, serial, timeout, "list", {"live": bool(ns.live)},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "status":
        return call_provider(
            runner, adb_bin, serial, timeout, "status", {"id": ns.plugin_id},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "import":
        return handle_import(
            runner, adb_bin, serial, timeout, ns,
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "update":
        resp = call_provider(
            runner, adb_bin, serial, timeout, "update", {"id": ns.plugin_id},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
        if not ns.no_recheck and is_start_unconfirmed(resp):
            return recheck_after_start_unconfirmed(
                runner, adb_bin, serial, timeout, ns.plugin_id, None, resp,
                allow_wake_retry=allow_wake, sleeper=sleeper,
            )
        return resp
    if cmd in ("install", "enable", "disable", "uninstall"):
        return call_provider(
            runner, adb_bin, serial, timeout, cmd, {"id": ns.plugin_id},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "configure":
        cfg = parse_configure_payload(ns)
        return call_provider(
            runner, adb_bin, serial, timeout, "configure", {"id": ns.plugin_id, "config": cfg},
            allow_wake_retry=allow_wake, sleeper=sleeper,
        )
    if cmd == "operate":
        return call_provider(
            runner,
            adb_bin,
            serial,
            timeout,
            "operate",
            {"id": ns.plugin_id, "operation": ns.operation},
            allow_wake_retry=allow_wake,
            sleeper=sleeper,
        )
    if cmd == "monet":
        sub_cmd = ns.monet_command
        if sub_cmd == "status":
            return call_provider(
                runner, adb_bin, serial, timeout, "monet_status", {"preview": not ns.no_preview},
                allow_wake_retry=allow_wake, sleeper=sleeper,
            )
        if sub_cmd == "set":
            if ns.mode is None and ns.seed is None and ns.corners is None:
                raise CliCtlError("monet set 至少需要传入 --mode、--seed 或 --corners", "INVALID_ARGUMENT")
            if ns.seed is not None:
                if not SEED_RE.match(ns.seed):
                    raise CliCtlError("seed 必须是 #RRGGBB 或 #FFRRGGBB", "INVALID_ARGUMENT")
                if ns.mode is not None and ns.mode != "fixed":
                    raise CliCtlError("仅 fixed 模式支持指定 --seed", "INVALID_ARGUMENT")
            payload: Dict[str, Any] = {}
            if ns.mode is not None:
                payload["mode"] = ns.mode
            if ns.seed is not None:
                payload["seed"] = ns.seed
            if ns.corners is not None:
                payload["corners"] = ns.corners
            return call_provider(
                runner, adb_bin, serial, timeout, "monet_set", payload,
                allow_wake_retry=allow_wake, sleeper=sleeper,
            )
        if sub_cmd == "rollback":
            return call_provider(
                runner, adb_bin, serial, timeout, "monet_rollback", {},
                allow_wake_retry=allow_wake, sleeper=sleeper,
            )
    raise CliCtlError(f"未知命令: {cmd}", "INVALID_METHOD")


def format_human(resp: Dict[str, Any]) -> str:
    if not resp.get("ok"):
        return f"ERROR [{resp.get('code', 'FAILED')}]: {resp.get('error', '操作失败')}"
    return json.dumps(resp.get("data", {}), ensure_ascii=False, indent=2)


def main(
    argv: Optional[Sequence[str]] = None,
    runner: Optional[Runner] = None,
    sleeper: Optional[Sleeper] = None,
) -> int:
    parser = build_parser()
    ns = parser.parse_args(list(argv) if argv is not None else None)
    active_runner = runner or default_runner
    active_sleeper = sleeper or time.sleep
    try:
        adb_bin = resolve_adb(ns.adb)
        resp = dispatch_command(ns, active_runner, adb_bin, sleeper=active_sleeper)
        if ns.json:
            print(json.dumps(resp, ensure_ascii=False))
        else:
            print(format_human(resp), file=sys.stdout if resp.get("ok") else sys.stderr)
        return 0 if resp.get("ok") else 1
    except CliCtlError as exc:
        err_obj = {"protocol": 1, "ok": False, "code": exc.code, "error": str(exc)}
        if getattr(ns, "json", False):
            print(json.dumps(err_obj, ensure_ascii=False))
        else:
            print(f"ERROR [{exc.code}]: {exc}", file=sys.stderr)
        return 1
    except subprocess.TimeoutExpired as exc:
        err_obj = {"protocol": 1, "ok": False, "code": "TIMEOUT", "error": f"ADB 命令超时: {exc}"}
        if getattr(ns, "json", False):
            print(json.dumps(err_obj, ensure_ascii=False))
        else:
            print(f"ERROR [TIMEOUT]: ADB 命令超时: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
