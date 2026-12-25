"""Offline checks of the real console protocol and process cleanup. Requires no server or EULA."""

from contextlib import redirect_stderr, redirect_stdout
import io
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import paper_smoke as smoke


# A real child exercises stdin buffering, log consumption, timeouts and exit status.
CONSOLE = """
import signal, sys, time
mode = sys.argv[1]
if mode == "stubborn":
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
print("[bootstrap] Loading Paper 26.2-92-ver/26.2")
print("Starting Minecraft server on 127.0.0.1:0")
print("[CommandPrompterPaper] CommandPrompterPaper v3.4.0 enabled.")
print("CommandPrompterPaper v3.4.0")
print('Done (1.0s)! For help, type "help"')
if mode == "stubborn":
    time.sleep(30)
for expected in ("version", "reload", "version"):
    received = input()
    if received == "stop":
        sys.exit(0)
    if received != "commandprompter " + expected:
        sys.exit(2)
    if mode == "silent":
        continue
    if expected == "reload":
        print("Failed to reload: bad config" if mode == "bad" else "Configuration reloaded.")
    else:
        print("CommandPrompterPaper v3.4.0")
if input() != "stop":
    sys.exit(3)
if mode != "no-disable":
    print("[CommandPrompterPaper] CommandPrompterPaper disabled.")
sys.exit(9 if mode == "crash" else 0)
"""


class PaperSmokeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.log = Path(temporary.name) / "console.log"

    def run_console(self, mode, version="3.4.0"):
        with self.log.open("wb") as console, subprocess.Popen(
            [sys.executable, "-u", "-c", CONSOLE, mode],
            stdin=subprocess.PIPE, stdout=console, stderr=subprocess.STDOUT,
        ) as process, redirect_stdout(io.StringIO()):
            self.child = process
            try:
                smoke.exercise(process, self.log, "26.2-92", version, startup=3, command=1, shutdown=3)
            finally:
                smoke.cleanup(process, grace=0.5)

    def test_packaged_version_reload_version_stop(self):
        self.run_console("happy")
        self.assertEqual(0, self.child.returncode)

    def test_early_version_text_cannot_satisfy_the_command(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "Timeout during version"):
            self.run_console("silent")
        self.assertEqual(0, self.child.returncode)

    def test_reload_failure_reports_the_server_error_and_stops(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "reload failed: Failed to reload: bad config"):
            self.run_console("bad")
        self.assertEqual(0, self.child.returncode)

    def test_shutdown_requires_both_plugin_disable_and_clean_exit(self):
        for mode, reason in [("no-disable", "during disable"), ("crash", "with 9 during shutdown")]:
            with self.subTest(mode=mode), self.assertRaisesRegex(smoke.SmokeFailure, reason):
                self.run_console(mode)

    def test_shutdown_drains_output_flushed_between_eof_and_exit(self):
        self.run_console("happy")

        # Replay a complete session and force the JVM's last write to race the EOF check.
        def observe_exit():
            with self.log.open("ab") as console:
                console.write(b"[ERROR] Final save failed\n")
            return 0

        child = SimpleNamespace(stdin=io.BytesIO(), poll=observe_exit, returncode=0)
        with redirect_stdout(io.StringIO()), self.assertRaisesRegex(
            smoke.SmokeFailure, "shutdown failed: .*Final save failed"
        ):
            smoke.exercise(child, self.log, "26.2-92", "3.4.0", startup=3, command=1, shutdown=3)

    @unittest.skipUnless(os.name == "posix", "POSIX signal handling")
    def test_unresponsive_process_is_killed_and_reaped(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "Timeout during version"):
            self.run_console("stubborn")
        self.assertEqual(-signal.SIGKILL, self.child.returncode)

    def test_no_live_run_without_explicit_opt_in(self):
        argv = ["paper_smoke.py", "--plugin", "plugin.jar", "--logs", "logs", "paper.jar"]
        with patch.dict(os.environ, {}, clear=True), patch.object(sys, "argv", argv), \
                patch.object(smoke, "run_server") as launch, redirect_stderr(io.StringIO()) as errors:
            with self.assertRaises(SystemExit):
                smoke.main()
            self.assertIn("PAPER_SMOKE_EULA", errors.getvalue())
            launch.assert_not_called()

    def test_reads_version_from_the_packaged_plugin(self):
        path = self.log.with_suffix(".jar")
        with ZipFile(path, "w") as jar:
            jar.writestr("paper-plugin.yml", "name: CommandPrompterPaper\nversion: '3.4.0-dev'\n")
            jar.writestr("dev/cyr1en/promptpaper/CommandPrompter.class", b"")
        self.assertEqual("3.4.0-dev", smoke.plugin_version(path))

    def test_loopback_only(self):
        props = dict(line.split("=", 1) for line in smoke.SERVER_PROPERTIES.splitlines())
        self.assertEqual("127.0.0.1", props["server-ip"])
        self.assertEqual("0", props["server-port"])
        for key in ("enable-rcon", "enable-query", "management-server-enabled"):
            self.assertEqual("false", props[key])
