#!/usr/bin/env python3
"""Offline unit tests for source/tools/owornate-ctl.py using a mock ADB runner."""

from __future__ import annotations

import base64
import importlib.util
import io
import json
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

TOOL_PATH = Path(__file__).resolve().parents[1] / "tools" / "owornate-ctl.py"
MAKE_RELEASE_PATH = Path(__file__).resolve().parents[1] / "make-release.ps1"
SPEC = importlib.util.spec_from_file_location("owornate_ctl", TOOL_PATH)
assert SPEC and SPEC.loader
CTL = importlib.util.module_from_spec(SPEC)
sys.modules["owornate_ctl"] = CTL
SPEC.loader.exec_module(CTL)


def make_bundle(obj: Dict[str, Any]) -> str:
    raw = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    b64 = base64.b64encode(raw).decode("ascii")
    return f"Result: Bundle[{{ok={'true' if obj.get('ok') else 'false'}, payload={b64}}}]\n"


def make_owo(path: Path, plugin_id: str, version_code: int, version_name: str = "1.1.2") -> Path:
    manifest = {
        "schemaVersion": 1,
        "runtime": "launcher-v1",
        "permissions": ["root"],
        "device": {"model": "OW20W1", "firmware": "OW20W1_11_A.92", "sdk": 27, "abi": "armeabi-v7a"},
        "id": plugin_id,
        "name": "测试插件",
        "description": "cli unit fixture",
        "versionName": version_name,
        "versionCode": version_code,
        "settings": [],
    }
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("plugin.json", json.dumps(manifest, ensure_ascii=False))
        zf.writestr("hook.js", "// test\n")
    return path


class MockAdb:
    def __init__(self, uid: str = "0", app_running: bool = True) -> None:
        self.uid = uid
        self.app_running = app_running
        self.pidof_sequence: List[bool] = []
        self.calls: List[List[str]] = []
        self.fail_on_method: Optional[str] = None
        self.fail_inbox_move = False
        self.fail_content_call = False
        self.custom_response: Optional[Dict[str, Any]] = None
        self.provider_missing_calls = 0
        self.method_responses: Dict[str, List[Dict[str, Any]]] = {}

    def __call__(self, cmd: List[str], timeout: int) -> Tuple[int, str, str]:
        self.calls.append(cmd)
        args = cmd[1:]
        if args[:2] == ["-s", "WATCH1"]:
            args = args[2:]

        if args == ["shell", "id", "-u"]:
            return 0, f"{self.uid}\n", ""

        if args == ["shell", "pidof", "dev.codex.watchworkshop"]:
            running = self.pidof_sequence.pop(0) if self.pidof_sequence else self.app_running
            return (0, "12345\n", "") if running else (1, "", "")

        if args == [
            "shell", "am", "start", "--activity-no-animation", "-n",
            "dev.codex.watchworkshop/.MainActivity",
        ]:
            self.app_running = True
            return 0, "Starting: Intent { cmp=dev.codex.watchworkshop/.MainActivity }\n", ""

        if args == ["shell", "input", "keyevent", "3"]:
            return 0, "", ""

        if args[0] == "push":
            return 0, "1 file pushed\n", ""

        if args[0] == "shell" and "cli-inbox" in args[1] and "mv -f" in args[1]:
            if self.fail_inbox_move:
                return 1, "", "mv failed"
            return 0, "", ""

        if args[0] == "shell" and args[1].startswith("rm -f "):
            return 0, "", ""

        if args[:4] == ["shell", "content", "call", "--uri"]:
            method = args[args.index("--method") + 1]
            extra = args[args.index("--extra") + 1]
            assert extra.startswith("payload:s:")
            decoded = json.loads(base64.b64decode(extra[len("payload:s:"):]).decode("utf-8"))
            if self.provider_missing_calls > 0:
                self.provider_missing_calls -= 1
                return 0, "Error while accessing provider:dev.codex.watchworkshop.cli\n" \
                          "java.lang.IllegalStateException: Could not find provider: dev.codex.watchworkshop.cli\n", ""
            if self.fail_content_call:
                return 1, "", "content crashed"
            if method in self.method_responses and self.method_responses[method]:
                return 0, make_bundle(self.method_responses[method].pop(0)), ""
            if self.fail_on_method == method:
                return 0, make_bundle({
                    "protocol": 1,
                    "ok": False,
                    "code": "FAILED",
                    "error": f"模拟失败: {method}",
                }), ""
            if self.custom_response is not None:
                return 0, make_bundle(self.custom_response), ""
            return 0, make_bundle({
                "protocol": 1,
                "ok": True,
                "data": {"method": method, "echo": decoded, "中文": "你好\n换行"},
            }), ""

        return 1, "", f"unexpected adb command: {cmd}"


class CliCtlUnitTest(unittest.TestCase):
    def run_ctl(
        self,
        argv: List[str],
        adb: MockAdb,
        sleeps: Optional[List[float]] = None,
    ) -> Tuple[int, str, str]:
        out_buf = io.StringIO()
        err_buf = io.StringIO()

        def fake_sleep(sec: float) -> None:
            if sleeps is not None:
                sleeps.append(sec)

        with redirect_stdout(out_buf), redirect_stderr(err_buf):
            rc = CTL.main(["--adb", "adb", *argv], runner=adb, sleeper=fake_sleep)
        return rc, out_buf.getvalue(), err_buf.getvalue()

    def test_parse_bundle_output_with_chinese_and_newline(self) -> None:
        raw = make_bundle({"protocol": 1, "ok": True, "data": {"msg": "莫奈\n圆角"}})
        parsed = CTL.parse_bundle_output(raw)
        self.assertTrue(parsed["ok"])
        self.assertEqual(parsed["data"]["msg"], "莫奈\n圆角")

        with self.assertRaises(CTL.CliCtlError):
            CTL.parse_bundle_output("Service not found")

    def test_non_root_adb_rejected(self) -> None:
        adb = MockAdb(uid="2000")
        rc, out, err = self.run_ctl(["--json", "ping"], adb)
        self.assertEqual(rc, 1)
        resp = json.loads(out)
        self.assertFalse(resp["ok"])
        self.assertEqual(resp["code"], "ROOT_REQUIRED")
        self.assertEqual(len(adb.calls), 1)

    def test_ping_list_status_and_lifecycle_with_serial(self) -> None:
        adb = MockAdb()
        rc, out, _ = self.run_ctl(["-s", "WATCH1", "--json", "list", "--live"], adb)
        self.assertEqual(rc, 0)
        resp = json.loads(out)
        self.assertEqual(resp["data"]["method"], "list")
        self.assertTrue(resp["data"]["echo"]["live"])
        self.assertEqual(adb.calls[0][:3], ["adb", "-s", "WATCH1"])

        for cmd in ("status", "install", "enable", "disable", "update", "uninstall"):
            rc, out, _ = self.run_ctl(["--json", cmd, "dev.owornate.monet"], adb)
            self.assertEqual(rc, 0)
            resp = json.loads(out)
            self.assertEqual(resp["data"]["method"], cmd)
            self.assertEqual(resp["data"]["echo"]["id"], "dev.owornate.monet")

    def test_import_inbox_delivery_and_finally_cleans_both_tmp_and_inbox(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pkg = make_owo(Path(tmp) / "monet-1.1.2.owo", "dev.owornate.monet", 4)

            # 1) Normal import
            adb = MockAdb()
            rc, out, _ = self.run_ctl(["--json", "import", str(pkg), "--apply", "--enable"], adb)
            self.assertEqual(rc, 0)
            resp = json.loads(out)
            self.assertEqual(resp["data"]["method"], "import")
            echo = resp["data"]["echo"]
            self.assertRegex(echo["file"], r"^[0-9a-f-]{36}\.owo$")
            self.assertTrue(echo["apply"])
            self.assertTrue(echo["enable"])
            push_calls = [c for c in adb.calls if "push" in c]
            mv_calls = [c for c in adb.calls if c[-1].startswith("owner=$(stat")]
            rm_calls = [c for c in adb.calls if c[-1].startswith("rm -f ")]
            self.assertEqual(len(push_calls), 1)
            self.assertEqual(len(mv_calls), 1)
            self.assertIn("chmod 700 '/data/user/0/dev.codex.watchworkshop/cache/cli-inbox'", mv_calls[0][-1])
            self.assertIn("chmod 600", mv_calls[0][-1])
            self.assertEqual(len(rm_calls), 1)
            self.assertIn(f"/data/local/tmp/owornate-cli-{echo['file']}", rm_calls[0][-1])
            self.assertIn(f"/data/user/0/dev.codex.watchworkshop/cache/cli-inbox/{echo['file']}", rm_calls[0][-1])

            # 2) Failure during inbox move
            adb_mv_fail = MockAdb()
            adb_mv_fail.fail_inbox_move = True
            rc2, _, _ = self.run_ctl(["--json", "import", str(pkg)], adb_mv_fail)
            self.assertEqual(rc2, 1)
            rm_mv = [c for c in adb_mv_fail.calls if c[-1].startswith("rm -f ")]
            self.assertEqual(len(rm_mv), 1)
            self.assertIn("/data/local/tmp/owornate-cli-", rm_mv[0][-1])
            self.assertIn("/data/user/0/dev.codex.watchworkshop/cache/cli-inbox/", rm_mv[0][-1])

            # 3) Failure during content call (after mv)
            adb_call_fail = MockAdb()
            adb_call_fail.fail_content_call = True
            rc3, _, _ = self.run_ctl(["--json", "import", str(pkg)], adb_call_fail)
            self.assertEqual(rc3, 1)
            rm_call = [c for c in adb_call_fail.calls if c[-1].startswith("rm -f ")]
            self.assertEqual(len(rm_call), 1)
            self.assertIn("/data/local/tmp/owornate-cli-", rm_call[0][-1])
            self.assertIn("/data/user/0/dev.codex.watchworkshop/cache/cli-inbox/", rm_call[0][-1])

    def test_configure_variants_and_operate(self) -> None:
        adb = MockAdb()
        rc, out, _ = self.run_ctl(
            ["--json", "configure", "dev.example.s", "--set", "a=1", "--set", "b=two"], adb
        )
        self.assertEqual(rc, 0)
        self.assertEqual(
            json.loads(out)["data"]["echo"]["config"],
            {"a": "1", "b": "two"},
        )

        rc, out, _ = self.run_ctl(
            ["--json", "configure", "dev.example.a", "--json-data", '{"threshold":80}'], adb
        )
        self.assertEqual(rc, 0)
        self.assertEqual(json.loads(out)["data"]["echo"]["config"], {"threshold": 80})

        with tempfile.TemporaryDirectory() as tmp:
            cfg = Path(tmp) / "cfg.json"
            cfg.write_text('{"mode":"dark"}', encoding="utf-8")
            rc, out, _ = self.run_ctl(
                ["--json", "configure", "dev.example.a", "--file", str(cfg)], adb
            )
            self.assertEqual(rc, 0)
            self.assertEqual(json.loads(out)["data"]["echo"]["config"], {"mode": "dark"})

        rc, out, _ = self.run_ctl(["--json", "operate", "dev.example.a", "sync"], adb)
        self.assertEqual(rc, 0)
        self.assertEqual(
            json.loads(out)["data"]["echo"],
            {"id": "dev.example.a", "operation": "sync"},
        )

    def test_monet_commands_and_remote_failure_exit_code(self) -> None:
        adb = MockAdb()
        rc, out, _ = self.run_ctl(["--json", "monet", "status", "--no-preview"], adb)
        self.assertEqual(rc, 0)
        self.assertEqual(json.loads(out)["data"]["echo"], {"preview": False})

        rc, out, _ = self.run_ctl(
            ["--json", "monet", "set", "--seed", "#91BDFF", "--corners", "false"], adb
        )
        self.assertEqual(rc, 0)
        self.assertEqual(
            json.loads(out)["data"]["echo"],
            {"seed": "#91BDFF", "corners": False},
        )

        rc, out, _ = self.run_ctl(["--json", "monet", "set", "--mode", "auto", "--seed", "#91BDFF"], adb)
        self.assertEqual(rc, 1)
        self.assertEqual(json.loads(out)["code"], "INVALID_ARGUMENT")

        rc, out, _ = self.run_ctl(["--json", "monet", "rollback"], adb)
        self.assertEqual(rc, 0)
        self.assertEqual(json.loads(out)["data"]["method"], "monet_rollback")

        adb.fail_on_method = "ping"
        rc, out, err = self.run_ctl(["ping"], adb)
        self.assertEqual(rc, 1)
        self.assertIn("ERROR [FAILED]", err)

    def test_cold_start_auto_wake_and_return_home(self) -> None:
        adb = MockAdb(app_running=False)
        adb.pidof_sequence = [False, False, True]
        sleeps: List[float] = []
        rc, out, _ = self.run_ctl(["--json", "ping"], adb, sleeps=sleeps)
        self.assertEqual(rc, 0)
        self.assertEqual(json.loads(out)["data"]["method"], "ping")
        self.assertEqual(
            adb.calls,
            [
                ["adb", "shell", "id", "-u"],
                ["adb", "shell", "pidof", "dev.codex.watchworkshop"],
                ["adb", "shell", "am", "start", "--activity-no-animation", "-n", "dev.codex.watchworkshop/.MainActivity"],
                ["adb", "shell", "pidof", "dev.codex.watchworkshop"],
                ["adb", "shell", "pidof", "dev.codex.watchworkshop"],
                ["adb", "shell", "input", "keyevent", "3"],
                adb.calls[-1],
            ],
        )
        self.assertEqual(adb.calls[-1][:5], ["adb", "shell", "content", "call", "--uri"])
        self.assertEqual(sleeps, [CTL.WAKE_POLL_INTERVAL, CTL.WAKE_SETTLE_SECONDS])

    def test_provider_missing_retry_and_no_wake_flag(self) -> None:
        adb = MockAdb(app_running=True)
        adb.provider_missing_calls = 1
        rc, out, _ = self.run_ctl(["--json", "ping"], adb)
        self.assertEqual(rc, 0)
        self.assertEqual(json.loads(out)["data"]["method"], "ping")
        am_calls = [c for c in adb.calls if c[1:3] == ["shell", "am"]]
        home_calls = [c for c in adb.calls if c[1:4] == ["shell", "input", "keyevent"]]
        content_calls = [c for c in adb.calls if c[1:4] == ["shell", "content", "call"]]
        self.assertEqual(len(am_calls), 1)
        self.assertEqual(len(home_calls), 1)
        self.assertEqual(len(content_calls), 2)

        adb_no_wake = MockAdb(app_running=False)
        adb_no_wake.provider_missing_calls = 1
        rc2, out2, _ = self.run_ctl(["--no-wake", "--json", "ping"], adb_no_wake)
        self.assertEqual(rc2, 1)
        self.assertEqual(json.loads(out2)["code"], "INVALID_BUNDLE")
        self.assertEqual([c for c in adb_no_wake.calls if c[1:3] == ["shell", "am"]], [])

    def test_start_unconfirmed_recheck_recovered_and_unready(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pkg = make_owo(Path(tmp) / "monet-1.1.2.owo", "dev.owornate.monet", 4)

            # 1) import --apply returns START_UNCONFIRMED -> status recovers with ready + versionCode=4
            adb = MockAdb()
            adb.method_responses["import"] = [{
                "protocol": 1, "ok": False, "code": "FAILED",
                "error": "操作失败，请重试（START_UNCONFIRMED）",
            }]
            adb.method_responses["status"] = [{
                "protocol": 1, "ok": True,
                "data": {
                    "id": "dev.owornate.monet", "versionName": "1.1.2", "versionCode": 4,
                    "kind": "ready", "enabled": True,
                },
            }]
            sleeps: List[float] = []
            rc, out, _ = self.run_ctl(["--json", "import", str(pkg), "--apply"], adb, sleeps=sleeps)
            self.assertEqual(rc, 0)
            resp = json.loads(out)
            self.assertTrue(resp["ok"])
            self.assertTrue(resp["data"]["recheckedAfterStartUnconfirmed"])
            self.assertEqual(resp["data"]["versionCode"], 4)
            self.assertEqual(resp["data"]["status"]["kind"], "ready")
            self.assertEqual(sleeps, [CTL.START_RECHECK_DELAY])

            # 2) update returns START_UNCONFIRMED -> status still installed (unready) -> rc=1 with guidance
            adb_unready = MockAdb()
            adb_unready.method_responses["update"] = [{
                "protocol": 1, "ok": False, "code": "FAILED",
                "error": "操作失败，请重试（START_UNCONFIRMED）",
            }]
            adb_unready.method_responses["status"] = [{
                "protocol": 1, "ok": True,
                "data": {
                    "id": "dev.owornate.monet", "versionName": "1.1.2", "versionCode": 4,
                    "kind": "installed", "enabled": True,
                },
            }]
            rc2, out2, _ = self.run_ctl(["--json", "update", "dev.owornate.monet"], adb_unready)
            self.assertEqual(rc2, 1)
            resp2 = json.loads(out2)
            self.assertFalse(resp2["ok"])
            self.assertIn("installed", resp2["error"])
            self.assertIn("owornate-ctl.py status dev.owornate.monet", resp2["error"])
            self.assertEqual(resp2["recheck"]["kind"], "installed")

            # 3) --no-recheck skips status follow-up
            adb_no_recheck = MockAdb()
            adb_no_recheck.method_responses["update"] = [{
                "protocol": 1, "ok": False, "code": "FAILED",
                "error": "操作失败，请重试（START_UNCONFIRMED）",
            }]
            rc3, out3, _ = self.run_ctl(
                ["--no-recheck", "--json", "update", "dev.owornate.monet"], adb_no_recheck
            )
            self.assertEqual(rc3, 1)
            resp3 = json.loads(out3)
            self.assertEqual(resp3["error"], "操作失败，请重试（START_UNCONFIRMED）")
            content_calls = [c for c in adb_no_recheck.calls if c[1:4] == ["shell", "content", "call"]]
            self.assertEqual(len(content_calls), 1)

    def test_make_release_includes_tools_dir(self) -> None:
        text = MAKE_RELEASE_PATH.read_text(encoding="utf-8")
        self.assertRegex(
            text,
            r"foreach\s*\(\s*\$dir\s+in\s+@\([^)]*'tools'[^)]*\)\s*\)",
        )


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(CliCtlUnitTest)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    sys.exit(0 if result.wasSuccessful() else 1)
