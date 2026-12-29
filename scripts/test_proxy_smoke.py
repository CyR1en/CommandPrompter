"""Offline checks of the proxy harness. Requires no proxy, Java or network."""

import asyncio
from contextlib import redirect_stderr, redirect_stdout
import hashlib
import io
import json
import os
from pathlib import Path
import signal
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid
from zipfile import ZipFile

import proxy_smoke as smoke


ALICE = uuid.UUID("a0a1a2a3-a4a5-a6a7-a8a9-aaabacadaeaf")

# Worked out with openssl from the description of the format:
#   printf 'commandprompter:net' | openssl dgst -sha256 -mac HMAC -macopt key:secret
#   printf 'B<session><message>' | openssl dgst -sha256 -mac HMAC -macopt hexkey:<that key>
KEY = bytes.fromhex("03f0d60317e6fedd45bd8b39004df1c970b4d8d2a83856f5e5b3948c15214ec1")
SESSION = bytes(range(16))
MESSAGE = bytes.fromhex("22" "0000000000000001" "0002" "6869")  # PROMPT, number 1, "hi"
SIGNATURE = bytes.fromhex("00fb805f558bc3583c0f562d320a98de")


class MessageTest(unittest.TestCase):
    def test_fields_have_the_layout_of_the_format(self):
        for letter, value, wanted in [
            ("B", 200, "c8"),
            ("?", True, "01"),
            ("i", -2, "fffffffe"),
            ("q", 258, "0000000000000102"),
            ("S", "h\u00e9", "0003" "68c3a9"),
            ("T", ["a", ""], "0002" "0001" "61" "0000"),
            ("U", ALICE, "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"),
            ("H", bytes(range(32)), bytes(range(32)).hex()),
            ("R", b"\x01\x02", "0102"),
        ]:
            with self.subTest(letter=letter):
                self.assertEqual(wanted, smoke.pack(letter, value).hex())
                self.assertEqual([value], smoke.unpack(letter, bytes.fromhex(wanted)))

    def test_missing_and_extra_bytes_are_errors(self):
        for layout, data in [("q", bytes(7)), ("S", b"\x00\x02a"), ("i", bytes(5)), ("", b"x")]:
            with self.subTest(layout=layout), self.assertRaises(smoke.SmokeFailure):
                smoke.unpack(layout, data)
        with self.assertRaisesRegex(smoke.SmokeFailure, "after the last row"):
            smoke.unpack_rows("?", bytes.fromhex("00000001" "01" "ff"))

    def test_rows_have_a_count_of_four_bytes(self):
        data = bytes.fromhex("00000002" "0001" "61" "01" "0001" "62" "00")
        self.assertEqual([["a", True], ["b", False]], smoke.unpack_rows("S?", data))

    def test_orders(self):
        post = {"id": "a", "command": "say {0}", "execute_as": "console", "run_on": "proxy"}
        presets = json.dumps({"post_commands": [post]}).encode()
        command = hashlib.sha256(b"proxy\ntrue\ntrue\n0\nsay {0}").digest()
        self.assertEqual(b"\x00", smoke.pack_orders(presets, []))
        self.assertEqual(
            b"\x02"
            + b"\x00\x0fpost_commands/a" + command + b"\x00" + b"\x00\x01" + b"\x00\x01x"
            + b"\x00\x01b" + bytes(32) + b"\x01" + smoke.id_of("Bob").bytes + b"\x00\x00",
            smoke.pack_orders(presets, [("post_commands/a", ["x"]), ("b", [], "Bob")]))

    def test_key_and_signature_match_values_worked_out_by_hand(self):
        self.assertEqual(KEY, smoke.link_key("secret"))
        sealed = smoke.seal(KEY, smoke.FROM_SERVER, SESSION, smoke.PROMPT, 1, b"\x00\x02hi")
        self.assertEqual(MESSAGE + SIGNATURE, sealed)
        self.assertEqual(
            [smoke.PROMPT, 1, b"\x00\x02hi"],
            smoke.open_sealed(KEY, smoke.FROM_SERVER, SESSION, MESSAGE + SIGNATURE))

    def test_signature_covers_key_direction_session_and_message(self):
        frame = MESSAGE + SIGNATURE
        for key, direction, session, message in [
            (bytes(32), smoke.FROM_SERVER, SESSION, frame),
            (KEY, smoke.FROM_PROXY, SESSION, frame),
            (KEY, smoke.FROM_SERVER, smoke.NO_SESSION, frame),
            (KEY, smoke.FROM_SERVER, SESSION, frame.replace(b"hi", b"ho")),
        ]:
            with self.assertRaisesRegex(smoke.SmokeFailure, "wrong signature"):
                smoke.open_sealed(key, direction, session, message)

    def test_offline_uuid(self):
        # What UUID.nameUUIDFromBytes("OfflinePlayer:Notch") gives in Java.
        self.assertEqual("b50ad385-829d-3141-a216-7e7d7539ba7f", str(smoke.id_of("Notch")))


class PacketTest(unittest.TestCase):
    def test_varint(self):
        for number, wanted in [(0, "00"), (127, "7f"), (128, "8001"), (25565, "ddc701")]:
            self.assertEqual(wanted, smoke.varint(number).hex())
            self.assertEqual(number, smoke.read_varint(io.BytesIO(bytes.fromhex(wanted))))

    def test_wire_sends_and_receives_the_same_frame(self):
        async def exchange():
            sent = bytearray()

            class Writer:
                write = sent.extend

                async def drain(self):
                    pass

            await smoke.Wire(None, Writer()).send(0x19, bytes(200))
            reader = asyncio.StreamReader()
            reader.feed_data(bytes(sent))
            return bytes(sent[:3]), await smoke.Wire(reader, None).receive()

        self.assertEqual((b"\xc9\x01\x19", (0x19, bytes(200))), asyncio.run(exchange()))


class CheckTest(unittest.TestCase):
    """A failed or missing check has to make the run fail."""

    def run_part(self, part, kind="velocity"):
        async def run():
            proxy = smoke.Proxy(kind, "26.2", smoke.Setup())
            await smoke.exercise(proxy, [part])
            return proxy.passed

        return asyncio.run(run())

    def test_failed_check_is_named(self):
        @smoke.checks(1)
        async def part(proxy):
            with proxy.check("lists players"):
                smoke.expect(["Cleo"], [], "players")

        with self.assertRaisesRegex(
                smoke.SmokeFailure, r"""check "lists players": players: expected \[\], got \['Cleo'"""):
            self.run_part(part)

    def test_unexpected_error_fails_the_check(self):
        @smoke.checks(1)
        async def part(proxy):
            with proxy.check("reads a number"):
                struct.unpack(">i", b"")

        with self.assertRaisesRegex(smoke.SmokeFailure, 'check "reads a number": error'):
            self.run_part(part)

    def test_missing_check_fails(self):
        @smoke.checks(2)
        async def part(proxy):
            with proxy.check("the only one"):
                pass

        with self.assertRaisesRegex(smoke.SmokeFailure, "number of checks in part: expected 2, got 1"):
            self.run_part(part)

    def test_check_that_exists_on_one_proxy_only(self):
        @smoke.checks(0, bungee=1)
        async def part(proxy):
            if proxy.kind == "bungee":
                with proxy.check("restricted servers"):
                    pass

        self.assertEqual([], self.run_part(part))
        self.assertEqual(["restricted servers"], self.run_part(part, "bungee"))

    def test_same_name_twice_fails(self):
        @smoke.checks(2)
        async def part(proxy):
            for _ in range(2):
                with proxy.check("again"):
                    pass

        with self.assertRaisesRegex(smoke.SmokeFailure, 'two checks named "again"'):
            self.run_part(part)

    def test_error_in_a_simulated_server_fails_the_check_that_runs(self):
        async def broken():
            raise smoke.SmokeFailure("wrong signature")

        @smoke.checks(1)
        async def part(proxy):
            with proxy.check("hears from the proxy"):
                await asyncio.gather(
                    proxy.until(lambda: False, "message"), proxy.simulate(broken()))

        with self.assertRaisesRegex(smoke.SmokeFailure, "hears from the proxy.*wrong signature"):
            self.run_part(part)

    def test_waiting_ends(self):
        async def wait():
            proxy = smoke.Proxy("velocity", "26.2", smoke.Setup())
            await proxy.until(lambda: False, "answer", patience=0.01)

        with self.assertRaisesRegex(smoke.SmokeFailure, "no answer within 0.01 s"):
            asyncio.run(wait())

    def test_every_part_says_how_many_checks_it_makes(self):
        for parts, _ in smoke.CASES.values():
            for part in parts:
                self.assertGreater(part.checks["velocity"], 0)


class HelperTest(unittest.TestCase):
    def test_at_most(self):
        with smoke.at_most(5):
            pass
        with self.assertRaisesRegex(smoke.SmokeFailure, "instead of at most 0 s"):
            with smoke.at_most(0):
                pass

    def test_unpacked_libraries_stay_in_the_directory_of_the_case(self):
        async def run(root):
            proxy = smoke.Proxy("bungee", "26.2", smoke.Setup())
            proxy.stopping = True
            await proxy.launch("echo", ("-jar", "proxy.jar"), root, root / "proxy.log")
            await proxy.reading
            return proxy.text()

        with tempfile.TemporaryDirectory() as temp:
            self.assertEqual(f"-Djava.io.tmpdir={temp}/tmp -jar proxy.jar\n",
                             asyncio.run(run(Path(temp))))
            self.assertTrue(Path(temp, "tmp").is_dir())

    def test_generated_keys_have_to_differ(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(smoke, "GENERATED_KEYS", set()):
            proxy = smoke.Proxy("bungee", "26.2", smoke.Setup())
            proxy.data = Path(temp)
            proxy.output = b"Copy network.key to plugins/CommandPrompterPaper/"
            (proxy.data / "network.key").write_text("first\n")
            self.assertEqual("first", proxy.shared_secret())
            with self.assertRaisesRegex(smoke.SmokeFailure, "same network.key"):
                proxy.shared_secret()


class RunTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.plugin = self.root / "plugin.jar"
        with ZipFile(self.plugin, "w") as jar:
            jar.writestr("velocity-plugin.json", "{}")
            jar.writestr("bungee.yml", "")

    def run_main(self, run_case, *options):
        """The exit code and what was printed."""
        argv = ["proxy_smoke.py", "--plugin", str(self.plugin), "--probe", "probe.jar",
                "--logs", str(self.root / "logs"), "--cache", str(self.root), *options]
        printed = io.StringIO()
        code = 0
        with patch.object(sys, "argv", argv), patch.object(smoke, "run_case", run_case), \
                patch.object(smoke, "pinned_jar", lambda pin, *_: self.root / pin.file), \
                redirect_stdout(printed), redirect_stderr(printed):
            try:
                smoke.main()
            except SystemExit as stop:
                code = stop.code
        return code, printed.getvalue()

    def test_runs_every_case_on_both_proxies_and_all_versions(self):
        ran = []

        async def run_case(options, jars, plugin, probe, *case):
            ran.append(case)
            return 1

        code, printed = self.run_main(run_case)
        self.assertEqual(0, code)
        self.assertEqual(len(ran), len(set(ran)))
        self.assertEqual({(kind, version, case) for kind in ("velocity", "bungee")
                          for version in ("26.1.2", "26.2", "26.3", "26.4.1")
                          for case in smoke.CASES}, set(ran))
        self.assertIn(f"{len(ran)} of {len(ran)} passed", printed)

    def test_one_failure_fails_the_run_and_names_proxy_version_and_check(self):
        async def run_case(options, jars, plugin, probe, kind, version, case):
            if (kind, version) == ("bungee", "26.3"):
                smoke.log_file(options, kind, version, case).write_text("the last line\n")
                raise smoke.SmokeFailure('check "a yes crosses servers": no answer')
            return 1

        code, printed = self.run_main(run_case, "approvals")
        self.assertEqual(1, code)
        self.assertIn("bungee on Minecraft 26.3, approvals\n"
                      '  check "a yes crosses servers": no answer\n', printed)
        self.assertIn("  | the last line", printed)
        self.assertIn("7 of 8 passed", printed)

    def test_whole_run_has_one_limit(self):
        started = []

        async def run_case(*_):
            started.append(None)
            await asyncio.sleep(30 if len(started) == 2 else 0)

        code, printed = self.run_main(
            run_case, "--at-once", "1", "--limit", "1", "velocity", "owner")
        # The second one uses up the time of those after it.
        self.assertEqual((1, 2), (code, len(started)))
        for version in ("26.2", "26.4.1"):
            self.assertIn(f"velocity on Minecraft {version}, owner\n"
                          "  did not finish within the 1 s", printed)
        self.assertIn("1 of 4 passed", printed)

    def test_a_closed_terminal_stops_every_case_unless_nohup_is_used(self):
        started, stopped = [], []

        async def run_case(options, jars, plugin, probe, *case):
            started.append(case)
            try:
                if len(started) == 2:
                    os.kill(os.getpid(), signal.SIGHUP)
                await asyncio.sleep(wait)
            finally:
                stopped.append(case)

        before = signal.getsignal(signal.SIGHUP)
        self.addCleanup(signal.signal, signal.SIGHUP, before)
        signal.signal(signal.SIGHUP, signal.SIG_DFL)  # these tests may run under nohup themselves
        wait = 30
        code, printed = self.run_main(run_case, "26.2", "owner")
        self.assertEqual((1, 2), (code, len(stopped)))
        self.assertIn("was cancelled", printed)
        signal.signal(signal.SIGHUP, signal.SIG_IGN)
        started.clear()
        wait = 0
        self.assertEqual(0, self.run_main(run_case, "26.2", "owner")[0])

    def test_only_a_few_proxies_at_once(self):
        running, most = 0, 0

        async def run_case(*_):
            nonlocal running, most
            running, most = running + 1, max(most, running + 1)
            await asyncio.sleep(0)
            running -= 1

        self.assertEqual(0, self.run_main(run_case, "--at-once", "3")[0])
        self.assertEqual(3, most)

    def test_plugin_without_the_proxy_part_is_refused(self):
        with ZipFile(self.plugin, "w") as jar:
            jar.writestr("velocity-plugin.json", "{}")
        code, printed = self.run_main(None)
        self.assertEqual(1, code)
        self.assertIn("has no bungee.yml", printed)

    def test_unknown_case_is_refused(self):
        code, printed = self.run_main(None, "velocity", "26.9")
        self.assertEqual(1, code)
        self.assertIn("No case matches velocity 26.9", printed)


class PinnedJarTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.cache = Path(temporary.name) / "cache"
        self.pin = smoke.Pin(
            "proxy.jar", hashlib.sha256(b"good").hexdigest(), "https://example.com/")
        quiet = redirect_stdout(io.StringIO())
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def fetch(self, served):
        with patch("urllib.request.urlopen", return_value=io.BytesIO(served)) as opened:
            return smoke.pinned_jar(self.pin, self.cache, False), opened.called

    def test_downloads_once_and_replaces_a_damaged_jar(self):
        path = self.cache / "proxy.jar"
        self.assertEqual((path, True), self.fetch(b"good"))
        self.assertEqual((path, False), self.fetch(b"good"))
        path.write_bytes(b"damaged")
        self.assertEqual((path, True), self.fetch(b"good"))
        self.assertEqual(b"good", path.read_bytes())

    def test_failed_download_is_tried_again_twice(self):
        lost = OSError("connection lost")
        for answers, calls in [([lost, lost, io.BytesIO(b"good")], 3), ([lost] * 4, 3)]:
            with self.subTest(answers=answers), patch("time.sleep"), \
                    patch("urllib.request.urlopen", side_effect=answers) as opened:
                if answers[-1] is lost:
                    (self.cache / "proxy.jar").unlink()
                    with self.assertRaisesRegex(smoke.SmokeFailure, "Could not.*connection lost"):
                        smoke.pinned_jar(self.pin, self.cache, False)
                else:
                    smoke.pinned_jar(self.pin, self.cache, False)
                self.assertEqual(calls, opened.call_count)

    def test_wrong_checksum_is_refused_and_not_kept(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "Checksum mismatch"):
            self.fetch(b"bad")
        self.assertFalse(self.cache.exists())

    def test_offline_never_downloads(self):
        with patch("urllib.request.urlopen") as opened, \
                self.assertRaisesRegex(smoke.SmokeFailure, "Missing or invalid jar"):
            smoke.pinned_jar(self.pin, self.cache, True)
        opened.assert_not_called()


class ProxyFilesTest(unittest.TestCase):
    def test_everything_is_on_loopback(self):
        ports = {name: 1000 + i for i, name in enumerate(smoke.SERVERS)}
        for files, name in ((smoke.velocity_files, "velocity.toml"), (smoke.bungee_files, "config.yml")):
            text = files(25000, ports, smoke.Setup())[name]
            for port in (25000, *ports.values()):
                self.assertIn(f"127.0.0.1:{port}", text)
            self.assertNotIn("0.0.0.0", text)
