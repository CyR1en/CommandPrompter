"""Offline checks of the network harness. Requires no server, proxy, Java or network."""

import asyncio
from contextlib import redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import network_smoke as smoke

ROOT = Path(__file__).parents[1]
PACKETS = {state: {side: {"minecraft:custom_payload": {"protocol_id": 1}}
                   for side in ("serverbound", "clientbound")}
           for state in ("configuration", "play")}


def network(root=Path("."), kind="velocity", allow=None):
    options = SimpleNamespace(allow=allow, plugin=None, probe=None, add_plugin=[], add_files=None)
    return smoke.Network(options, kind, "26.3", Path("paper.jar"), PACKETS, root, root)


class NbtTest(unittest.TestCase):
    def test_reads_back_what_it_writes(self):
        value = {"a": "h\u00e9", "b": {"number": 1.5}, "c": [1, -2]}
        self.assertEqual(value, smoke.read_nbt(io.BytesIO(smoke.nbt(value))))

    def test_reads_every_tag(self):
        for data, wanted in [
            ("00", None), ("01ff", -1), ("020102", 258), ("03fffffffe", -2),
            ("040000000000000003", 3), ("053f800000", 1.0), ("063ff0000000000000", 1.0),
            ("07000000020102", [1, 2]), ("0800026869", "hi"),
            ("0908000000020001610000", ["a", ""]), ("0c000000010000000000000007", [7]),
        ]:
            with self.subTest(data=data):
                stream = io.BytesIO(bytes.fromhex(data))
                self.assertEqual(wanted, smoke.read_nbt(stream))
                self.assertEqual(b"", stream.read())

    def test_unknown_tag_is_an_error(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "unknown NBT tag 99"):
            smoke.read_nbt(io.BytesIO(b"\x63"))

    def test_what_a_player_reads(self):
        for text, wanted in [
            ("hi", "hi"),
            ({"text": "a", "extra": [{"": "b"}, {"text": "c", "extra": ["d"]}]}, "abcd"),
            ({"translate": "joined", "with": [{"text": "Bob"}]}, "joined Bob"),
        ]:
            with self.subTest(text=text):
                self.assertEqual(wanted, smoke.plain(text))


class MenuTest(unittest.TestCase):
    def test_heads_are_in_order_and_buttons_are_found(self):
        menu = smoke.Menu({"title": "Who?", "slots": {
            "10": {"item": "PLAYER_HEAD", "name": "Cleo", "lore": []},
            "2": {"item": "PLAYER_HEAD", "name": "Bob", "lore": ["lobby"]},
            "51": {"item": "FEATHER", "name": "Next >>", "lore": ["1/1"]}}})
        self.assertEqual([("Bob", ["lobby"]), ("Cleo", [])], list(menu.heads().items()))
        self.assertEqual(51, menu.slot("Next"))
        with self.assertRaisesRegex(smoke.SmokeFailure, "there is no 'Dora'"):
            menu.slot("Dora")

    def test_a_head_is_clicked_until_it_counts(self):
        clicks = []

        async def run():
            alice = smoke.Player(network(), "Alice")
            alice.screen = smoke.Screen(1, "Who?")

            async def menu(_):
                return smoke.Menu({"title": "Who?", "slots": {
                    "2": {"item": "PLAYER_HEAD", "name": "Bob", "lore": []}}})

            async def click(_, slot):
                clicks.append(slot)
                if len(clicks) == 3:
                    alice.screen = None

            alice.menu, alice.click = menu, click
            await alice.picks("Bob")

        asyncio.run(run())
        self.assertEqual([2, 2, 2], clicks)


class ServerTest(unittest.TestCase):
    BOB = SimpleNamespace(name="Bob")

    def ask(self, question, **answer):
        """Asks a server whose probe gives this answer."""
        async def run():
            server = network().lobby

            def write(_):
                server.output += b"[10:00:00 INFO]: [SmokeProbe] %s\n" % json.dumps(
                    {"re": 1} | answer).encode()

            server.process = SimpleNamespace(stdin=SimpleNamespace(write=write))
            return await question(server)

        return asyncio.run(run())

    def test_an_error_is_not_taken_for_a_player_who_has_left(self):
        def linked(server):
            return server.linked(self.BOB)

        self.assertIs(True, self.ask(linked, linked=True, thread=True))
        self.assertIsNone(self.ask(linked, gone=True))
        with self.assertRaisesRegex(smoke.SmokeFailure, "failed on lobby: no such method"):
            self.ask(linked, error="no such method", thread=True)
        with self.assertRaisesRegex(smoke.SmokeFailure, "Bob is not on lobby"):
            self.ask(lambda server: server.ask("menu", self.BOB), gone=True)

    def test_a_proxy_that_does_not_stop_fails_the_run(self):
        async def run():
            here = network()
            here.process = SimpleNamespace(
                stdin=SimpleNamespace(write=lambda _: None), wait=asyncio.Event().wait)
            await here.end()

        with patch.object(smoke, "STARTUP", 0.01), \
                self.assertRaisesRegex(smoke.SmokeFailure, "the proxy did not stop within"):
            asyncio.run(run())


class SilenceTest(unittest.TestCase):
    """What a console says must not go unnoticed."""

    ERROR = ("[10:00:00 ERROR]: Could not pass event\n"
             "java.lang.IllegalStateException: Thread failed main thread check\n"
             "\tat dev.cyr1en.Some.thing(Some.java:1)\n")

    def test_complaints_are_found(self):
        for text in (self.ERROR, "[10:00:00 WARN]: odd\n", "> 10:00:00 [SEVERE] bad\n",
                     "java.lang.NullPointerException: null\n", "\tat a.b.C.d(C.java:3)\n"):
            with self.subTest(text=text):
                here = network()
                here.output = b"[10:00:00 INFO]: fine\n" + text.encode()
                with self.assertRaisesRegex(smoke.SmokeFailure, "the proxy said unexpectedly"):
                    here.expect_silence()

    def test_usual_and_allowed_messages_are_not(self):
        here = network(allow=re.compile("OtherPlugin"))
        here.output = (b"[10:00:00 WARN]: **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!\n"
                       b"[10:00:00 WARN]: [OtherPlugin] no licence\n"
                       b"[10:00:00 INFO]: No errors, no warnings\n")
        here.expect_silence()

    def test_an_expected_warning_covers_its_stack_trace_and_nothing_else(self):
        async def run(output):
            here = network()
            here.output = output.encode()
            await here.warns(here, "Could not pass event")
            here.expect_silence()
            here.expect_silence()

        with patch.object(smoke, "QUIET", 0):
            asyncio.run(run(self.ERROR + "[10:00:01 INFO]: fine\n"))
            with self.assertRaisesRegex(smoke.SmokeFailure, "10:00:01 ERROR"):
                asyncio.run(run(self.ERROR + self.ERROR.replace("10:00:00", "10:00:01")))

    def test_a_failed_check_repeats_what_the_consoles_said(self):
        here = network()
        with self.assertRaisesRegex(
                smoke.SmokeFailure, "no menu\n    the proxy said: .10:00:00 ERROR.: Could not pass"):
            with here.check("opens a menu"):
                here.output = self.ERROR.encode()
                raise smoke.SmokeFailure("no menu")

    def test_a_command_that_nobody_expected_is_found(self):
        here = network()
        here.lobby.process = object()
        here.lobby.output = b'[10:00:00 INFO]: [SmokeProbe] {"ran":"a","by":"A","thread":true}\n'
        with self.assertRaisesRegex(smoke.SmokeFailure, "commands that nobody expected on lobby"):
            here.expect_silence()

    def test_a_command_on_the_wrong_thread_is_found(self):
        here = network()
        here.lobby.output = b'[10:00:00 INFO]: [SmokeProbe] {"ran":"a","by":"A","thread":false}\n'
        with self.assertRaisesRegex(smoke.SmokeFailure, "right thread, on lobby"):
            asyncio.run(here.lobby.ran("a", "A"))


class FilesTest(unittest.TestCase):
    def test_everything_is_on_loopback_and_silent(self):
        for kind in ("velocity", "bungee"):
            files = network(kind=kind).lobby.files()
            self.assertIn("server-ip=127.0.0.1\n", files["server.properties"])
            self.assertIn("enable-rcon=false\n", files["server.properties"])
            self.assertIn("enable-query=false\n", files["server.properties"])
            self.assertEqual("enabled: false\n", files["plugins/bStats/config.yml"])

    def test_one_server_has_its_secret_in_the_environment(self):
        for kind in ("velocity", "bungee"):
            here = network(kind=kind)
            in_file = [here.forwarding_secret in server.files()["config/paper-global.yml"]
                       for server in (here.lobby, here.factions)]
            in_environment = [here.forwarding_secret in server.variables().values()
                              for server in (here.lobby, here.factions)]
            velocity = kind == "velocity"
            self.assertEqual(([velocity, False], [False, velocity]), (in_file, in_environment))

    def test_own_plugins_and_files_reach_every_server(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for name in ("plugin.jar", "probe.jar", "other.jar", "own/plugins/Other/config.yml",
                         "own/spigot.yml"):
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                (root / name).write_text(name)
            here = network(root)
            here.options.plugin, here.options.probe = root / "plugin.jar", root / "probe.jar"
            here.options.add_plugin = [root / "other.jar"]
            here.options.add_files = root / "own"
            here.lobby.install()
            for name in ("plugins/plugin.jar", "plugins/probe.jar", "plugins/other.jar",
                         "plugins/Other/config.yml", "eula.txt"):
                self.assertTrue((root / "lobby" / name).is_file(), name)
            self.assertEqual("own/spigot.yml", (root / "lobby/spigot.yml").read_text())


class SelectionTest(unittest.TestCase):
    def test_everything(self):
        networks = smoke.selected([])
        everything = {(kind, version, software) for kind in ("velocity", "bungee")
                      for software, version in smoke.SOFTWARE}
        self.assertEqual(everything - set(smoke.ON_REQUEST), set(networks))
        for index, words in enumerate(zip(*everything)):
            self.assertEqual(set(words), {network[index] for network in networks})
        self.assertEqual({network for network in everything if "folia" in network},
                         set(smoke.selected(["folia"])))
        ran = {part for parts in networks.values() for part in parts}
        self.assertEqual(set(smoke.PARTS), ran)
        for parts in networks.values():
            self.assertEqual({*smoke.PARTS} - {*smoke.SLOW_PARTS}, {*parts} - {*smoke.SLOW_PARTS})
            self.assertEqual(sorted(parts, key=smoke.PARTS.index), parts)

    def test_slow_parts_name_networks_that_exist(self):
        for networks in smoke.SLOW_PARTS.values():
            self.assertLessEqual(set(networks), set(smoke.selected([])))

    def test_one_part_on_one_network_comes_after_linking(self):
        self.assertEqual(
            {("bungee", "26.3", "folia"): [smoke.linking, smoke.crowd]},
            smoke.selected(["bungee", "26.3", "folia", "crowd"]))

    def test_unknown_word_is_refused(self):
        with self.assertRaisesRegex(smoke.SmokeFailure, "No network matches velocty"):
            smoke.selected(["velocty", "menus"])

    def test_paper_builds_are_those_of_the_paper_smoke_test(self):
        build = (ROOT / "prompt-paper/build.gradle.kts").read_text()
        pins = re.findall(r'SmokeBuild\("(.+?)", (\d+), "([0-9a-f]{64})"\)', build)
        self.assertEqual(
            {version: (int(number), checksum) for version, number, checksum in pins},
            {version: pin for (software, version), pin in smoke.SOFTWARE.items()
             if software == "paper"})


class RunTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.plugin = self.root / "plugin.jar"
        with ZipFile(self.plugin, "w") as jar:
            jar.writestr("velocity-plugin.json", "{}")
            jar.writestr("bungee.yml", "")

    def run_main(self, run_network, *options, eula="true"):
        """The exit code and what was printed."""
        async def prepare(*_):
            return Path("paper.jar"), PACKETS

        argv = ["network_smoke.py", "--plugin", str(self.plugin), "--logs", str(self.root / "logs"),
                *options]
        printed = io.StringIO()
        code = 0
        environment = {} if eula is None else {"PAPER_SMOKE_EULA": eula}
        with patch.object(sys, "argv", argv), patch.dict(os.environ, environment), \
                patch.object(smoke, "run_network", run_network), \
                patch.object(smoke, "pinned_jar", lambda pin, *_: self.root / pin.file), \
                patch.object(smoke, "prepare", prepare), \
                redirect_stdout(printed), redirect_stderr(printed):
            if eula is None:
                os.environ.pop("PAPER_SMOKE_EULA", None)
            try:
                smoke.main()
            except SystemExit as stop:
                code = stop.code
        return code, printed.getvalue()

    def test_nothing_runs_without_the_eula(self):
        ran = []

        async def run_network(*network):
            ran.append(network)

        for eula in (None, "", "false", "TRUE", "1"):
            with self.subTest(eula=eula):
                code, printed = self.run_main(run_network, eula=eula)
                self.assertEqual(2, code)
                self.assertIn("require PAPER_SMOKE_EULA=true", printed)
        self.assertEqual([], ran)

    def test_two_networks_at_once(self):
        running, most, ran = 0, 0, []

        async def run_network(options, proxies, prepared, parts, *network):
            nonlocal running, most
            ran.append(network)
            running, most = running + 1, max(most, running + 1)
            await asyncio.sleep(0)
            running -= 1

        self.assertEqual(0, self.run_main(run_network)[0])
        self.assertEqual(2, most)
        self.assertEqual(set(smoke.selected([])), set(ran))

    def test_one_failure_fails_the_run_and_names_network_and_check(self):
        async def run_network(options, proxies, prepared, parts, kind, version, software):
            if kind == "bungee":
                logs = options.logs / f"{kind}-{software}-{version}"
                logs.mkdir(parents=True)
                (logs / "lobby.log").write_text("the last line\n")
                raise smoke.SmokeFailure('menus: check "a click counts": no command')
            return 1

        code, printed = self.run_main(run_network, "26.2", "menus")
        self.assertEqual(1, code)
        self.assertIn("bungee on Minecraft 26.2, paper\n"
                      '  menus: check "a click counts": no command\n', printed)
        self.assertIn("  lobby | the last line", printed)
        self.assertIn("1 of 2 passed", printed)


if __name__ == "__main__":
    unittest.main()
