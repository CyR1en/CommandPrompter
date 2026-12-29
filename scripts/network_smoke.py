"""Run packaged CommandPrompter on disposable networks: a real proxy with two real servers.

Only the players are simulated. They do everything through the protocol, as a real client does.
A small plugin of our own on both servers says what a menu shows and which commands ran. See
docs/network-smoke.md.
"""

import argparse
import asyncio
import contextlib
from collections import deque
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import sys
import tempfile
import time
from zipfile import BadZipFile

from proxy_smoke import (
    CHANNEL, HOST, PROXIES, QUIET, Client, Console, Pin, Proxy, Setup, SmokeFailure, brief,
    check_plugin, checks, exercise, expect, expect_in, free_port, id_of, label, pinned_jar,
    read_string, read_varint, reason, run_all, skin_of, stop_on_signals, string, varint)

# Seconds before a player reacts. A question is on its way a moment before the server is ready for
# the answer, which nobody can notice who needs longer than a tick.
HUMAN = 0.1
STARTUP = 120  # seconds until a server is ready, or has stopped
RUN_LIMIT = 900  # seconds for the whole run
PROBE = Path(__file__).parents[1] / "prompt-paper/build/network-smoke/SmokeProbe.jar"
# Where Gradle keeps them too.
CACHES = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle",
              "caches/commandprompter")
NOISE = re.compile(
    r"\b(WARN|WARNING|ERROR|SEVERE|FATAL)\b|\bException\b|\w(Exception|Error):|^\s+at [\w.$/@]+\(",
    re.MULTILINE)
# A stack trace belongs to the line above it that has a time. BungeeCord's prompt can come before.
MESSAGE = re.compile(r"\n(?=[> ]*\[?\d\d:\d\d:\d\d )")


# ---- What the server sends a client ----------------------------------------------------------


def read(layout, stream):
    """Reads one number for each letter of struct."""
    return struct.unpack(">" + layout, stream.read(struct.calcsize(">" + layout)))


def read_nbt(stream, kind=None):
    """The value of one tag. Texts and dialogs are sent as these."""
    if kind is None:
        kind = stream.read(1)[0]
    if kind == 0:
        return None
    if kind in (1, 2, 3, 4, 5, 6):
        return read("bhiqfd"[kind - 1], stream)[0]
    if kind == 8:
        return stream.read(read("H", stream)[0]).decode(errors="replace")
    if kind == 9:
        inner, size = read("Bi", stream)
        return [read_nbt(stream, inner) for _ in range(size)]
    if kind == 10:
        found = {}
        while inner := stream.read(1)[0]:
            name = read_nbt(stream, 8)
            found[name] = read_nbt(stream, inner)
        return found
    if kind in (7, 11, 12):
        size = read("i", stream)[0]
        return list(read(f"{size}{'biq'[(7, 11, 12).index(kind)]}", stream))
    raise SmokeFailure(f"unknown NBT tag {kind}")


def nbt(value):
    """A tag with its type in front, for what the answer of a dialog is made of."""
    if isinstance(value, str):
        text = value.encode()
        return b"\x08" + struct.pack(">H", len(text)) + text
    if isinstance(value, float):
        return b"\x05" + struct.pack(">f", value)
    if isinstance(value, list):
        return b"\x0b" + struct.pack(f">i{len(value)}i", len(value), *value)
    out = b"\x0a"
    for name, inner in value.items():
        tag, key = nbt(inner), name.encode()
        out += tag[:1] + struct.pack(">H", len(key)) + key + tag[1:]
    return out + b"\x00"


def plain(text):
    """What a player reads."""
    if isinstance(text, str):
        return text
    if isinstance(text, list):
        return "".join(plain(part) for part in text)
    # In a list with different kinds of tags, a plain text is a compound with an empty name.
    own = text.get("text", text.get("", ""))
    if "translate" in text:
        own = " ".join([text["translate"], *(plain(part) for part in text.get("with", ()))])
    return own + "".join(plain(part) for part in text.get("extra", ()))


def parts(value, key):
    """Every compound inside that has this key."""
    if isinstance(value, dict):
        if key in value:
            yield value
        for inner in value.values():
            yield from parts(inner, key)
    elif isinstance(value, list):
        for inner in value:
            yield from parts(inner, key)


# ---- The players -----------------------------------------------------------------------------


class Screen:
    """A menu that is open for a player. The state is the number of its last update."""

    def __init__(self, ident, title):
        self.ident, self.title, self.state = ident, title, None


class Menu:
    """What the probe sees in a menu. slots has item, name, lore and maybe skin by number."""

    def __init__(self, facts):
        self.title = facts["title"]
        self.slots = {int(slot): item for slot, item in facts["slots"].items()}

    def heads(self):
        """The text below each head, by name and in order."""
        return {item["name"]: item["lore"] for _, item in sorted(self.slots.items())
                if item["item"] == "PLAYER_HEAD"}

    def skin(self, name):
        return self.slots[self.slot(name)].get("skin")

    def slot(self, name):
        for slot, item in self.slots.items():
            if name in item["name"]:
                return slot
        raise SmokeFailure(f"there is no {name!r} in {brief(self.slots)}")


class Player(Client):
    """Someone who plays through the proxy. chat has what they read there, newest last."""

    def __init__(self, network, name, listens=False):
        """A client that listens has told the server that it knows the plugin's channel."""
        super().__init__(network, name)
        self.names, self.ids, self.listens = network.packet_names, network.packet_ids, listens
        self.screen = self.dialog = self.server = None
        self.reading = asyncio.Event()  # cleared while the client reads nothing
        self.reading.set()

    async def play(self):
        state = "configuration"
        with contextlib.suppress(asyncio.IncompleteReadError, ConnectionError):
            await self.settings()
            while True:
                await self.reading.wait()
                packet, body = await self.wire.receive()
                name, stream = self.names[state].get(packet), io.BytesIO(body)
                if name in ("keep_alive", "ping", "select_known_packs"):
                    # A client that has the packs of the server is not sent their contents.
                    answer = "pong" if name == "ping" else name
                    await self.wire.send(self.ids[state][answer], body)
                elif name == "disconnect":
                    raise SmokeFailure(f"{self.name} was disconnected: {body[:300]}")
                elif name == "finish_configuration":
                    await self.wire.send(self.ids[state][name])
                    state = "play"
                elif name == "start_configuration":
                    await self.wire.send(self.ids[state]["configuration_acknowledged"])
                    state, self.screen, self.dialog = "configuration", None, None
                elif state == "play":
                    await self.see(name, stream)
                self.proxy.changed.set()
        if not self.leaving:
            raise SmokeFailure(f"{self.name} lost the connection")

    async def settings(self):
        ids = self.ids["configuration"]
        await self.wire.send(
            ids["client_information"], string("en_us") + bytes([2, 0, 1, 127, 1, 0, 1, 0]))
        if self.listens:
            await self.wire.send(
                ids["custom_payload"], string("minecraft:register") + CHANNEL.encode())

    async def send(self, name, body=b""):
        await self.wire.send(self.ids["play"][name], body)

    async def see(self, name, stream):
        if name == "login":
            self.joins += 1
        elif name == "player_position":
            teleport, place = read_varint(stream), stream.read(24)
            stream.read(24)
            await asyncio.sleep(HUMAN)
            answer = varint(teleport)
            if self.proxy.packets.protocol >= 777:
                answer += place + stream.read(8)
            await self.send("accept_teleportation", answer)
            await self.send("player_loaded")
        elif name == "chunk_batch_finished":
            await self.send("chunk_batch_received", struct.pack(">f", 25))
        elif name == "system_chat":
            self.chat.append(read_nbt(stream))
        elif name == "open_screen":
            ident, _ = read_varint(stream), read_varint(stream)
            self.screen = Screen(ident, plain(read_nbt(stream)))
        elif name in ("container_set_content", "container_set_slot"):
            if self.screen and read_varint(stream) == self.screen.ident:
                self.screen.state = read_varint(stream)
        elif name == "container_close":
            self.screen = None
        elif name == "show_dialog":
            if read_varint(stream) != 0:
                raise SmokeFailure("a dialog that is not sent in full")
            self.dialog = read_nbt(stream)
        elif name == "clear_dialog":
            self.dialog = None
        elif name == "custom_payload" and read_string(stream) == CHANNEL:
            self.leaked.append(stream.read())

    # What a person does.

    async def types(self, line):
        """Types a command, without the slash."""
        await self.send("chat_command", string(line))

    async def says(self, text):
        """Writes in the chat."""
        await asyncio.sleep(HUMAN)
        await self.send(
            "chat", string(text) + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(6))

    async def signs(self, line):
        """Types a command that a client signs, such as /msg. Nobody here has a key for it."""
        await self.send("chat_command_signed", string(line)
                        + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(1) + bytes(5))

    async def reads(self, text):
        """Waits for a chat message with this text, and forgets what was there before it."""
        def found():
            for index, message in enumerate(self.chat):
                if text in plain(message):
                    del self.chat[:index + 1]
                    return message
            return None

        try:
            return await self.proxy.until(found, f"message {text!r} for {self.name}")
        except SmokeFailure as error:
            shown = [plain(message) for message in self.chat]
            raise SmokeFailure(f"{error}, only {brief(shown)}") from None

    async def presses(self, button, message):
        """Clicks on a part of a chat message, which runs the command behind it."""
        for part in parts(message, "click_event"):
            if button in plain(part):
                await asyncio.sleep(HUMAN)
                await self.types(part["click_event"]["command"].removeprefix("/"))
                return
        raise SmokeFailure(f"there is no {button!r} to click in {plain(message)!r}")

    async def opens(self, line, title):
        """Types a command and returns the menu with this title that opens for it."""
        await self.types(line)
        return await self.menu(title)

    async def menu(self, title):
        """The menu that is open now."""
        def ready():
            return self.screen and self.screen.state is not None and self.screen.title == title

        try:
            await self.proxy.until(ready, f"menu {title!r} for {self.name}")
        except SmokeFailure as error:
            shown = [plain(message) for message in self.chat]
            raise SmokeFailure(f"{error}, only the messages {brief(shown)}") from None
        return Menu(await self.server.ask("menu", self))

    async def finds(self, title, name):
        """Whether the open menu has an item with this name."""
        return any(name in item["name"] for item in (await self.menu(title)).slots.values())

    async def heads(self, title):
        return (await self.menu(title)).heads()

    async def clicks(self, name):
        """Clicks on an item of the open menu."""
        screen = self.screen
        if not screen:
            raise SmokeFailure(f"{self.name} has no menu open to click on {name!r}")
        await self.click(screen, (await self.menu(screen.title)).slot(name))

    async def click(self, screen, slot):
        await self.send("container_click", varint(screen.ident) + varint(screen.state)
                        + struct.pack(">hb", slot, 0) + varint(0) + varint(0) + bytes(1))

    async def picks(self, name):
        """Clicks on a head until it counts. For some ticks after a change, a menu ignores clicks."""
        screen = self.screen
        slot = (await self.menu(screen.title)).slot(name)

        async def picked():
            if self.screen is screen:
                await self.click(screen, slot)
            return self.screen is not screen

        await self.proxy.eventually(picked, True)

    async def form(self):
        """Waits for a dialog and returns its first field."""
        await self.proxy.until(lambda: self.dialog, f"dialog for {self.name}")
        return self.dialog["inputs"][0]

    async def is_free(self):
        """Ends whatever is open."""
        if self.dialog:
            await self.answers("Cancel")
        elif self.screen:
            await self.closes()

    async def answers(self, button, **inputs):
        """Fills in the fields of the dialog and clicks on a button."""
        for part in parts(self.dialog, "action"):
            if button in plain(part["label"]):
                action = part["action"]
                payload = nbt(action["additions"] | inputs)
                self.dialog = None
                await asyncio.sleep(HUMAN)
                await self.send(
                    "custom_click_action", string(action["id"]) + varint(len(payload)) + payload)
                return
        raise SmokeFailure(f"there is no button {button!r} in {brief(self.dialog)}")

    async def closes(self):
        """Presses Escape in a menu, which ends the prompt."""
        def ended():
            return sum("Prompt cancelled" in plain(message) for message in self.chat)

        before = ended()
        ident, self.screen = self.screen.ident, None
        await self.send("container_close", varint(ident))
        await self.proxy.until(lambda: ended() > before, f"end of the prompt of {self.name}")


# ---- The servers -----------------------------------------------------------------------------

# What a healthy console prints as well. The first ones are about this test and its machine: servers
# in offline mode, a system that a library does not know, and players who do not move like people
# and are gone without a goodbye. No server here can reach Mojang.
USUAL = re.compile(
    r"OFFLINE/INSECURE MODE|make no attempt to authenticate|Whilst this makes it possible"
    r"|While this makes the game possible|Please see http|set \"online-mode\" to \"true\""
    r"|proxy is running in offline mode|didn't have a version set|Unable to parse version"
    r"|moved too quickly|Epoll is not working|sun\.misc\.Unsafe|reporting this to the maintainers"
    r"|Can't keep up|UpstreamBridge - \w+Exception: (Connection reset|Broken pipe)"
    r"|Failed to deliver packet, sending fallback .*\n.*ClosedChannelException"
    r"|Failed to request yggdrasil public key|: Failed to connect\n\S+MinecraftClientException"
    r"|unable to fetch uri for AUTHENTICATION/getPublicKeys"
    r"|encountered in com\.velocitypowered\.proxy\.connection\.client\.\S+\n.*Connection reset")


class NotHere(SmokeFailure):
    """The player is not on the server that was asked about them."""


async def halt(console, line):
    """Stops a proxy or a server as its owner does."""
    console.stopping = True
    console.process.stdin.write(line + b"\n")
    try:
        async with asyncio.timeout(STARTUP):
            await console.process.wait()
            await console.reading
    except TimeoutError:
        raise SmokeFailure(f"{console} did not stop within {STARTUP} s") from None
    expect(console.process.returncode, 0, f"exit code of {console}")


class Paper(Console):
    """A real Paper or Folia server."""

    def __init__(self, network, name, proxy=None):
        """The proxy is velocity or bungee. Without one, players join the server itself."""
        self.network, self.name, self.proxy = network, name, proxy
        self.changed, self.until, self.simulate = (
            network.changed, network.until, network.simulate)
        self.port = free_port()
        self.asked, self.heard = 0, 0  # questions to the probe, and commands that were expected
        self.root, self.log = network.root / name, network.logs / f"{name}.log"

    def __str__(self):
        return self.name

    async def start(self):
        """The port. The proxy has to know it before the server runs."""
        return self.port

    def files(self):
        velocity, bungee = self.proxy == "velocity", self.proxy == "bungee"
        secret = "another secret" if self.variables() else self.network.forwarding_secret
        return {
            "eula.txt": "eula=true\n",
            "server.properties": f"""server-ip={HOST}
server-port={self.port}
online-mode=false
white-list=false
enable-query=false
enable-rcon=false
management-server-enabled=false
command-spam-threshold-seconds=1000
chat-spam-threshold-seconds=1000
network-compression-threshold=-1
level-type=minecraft\\:flat
generator-settings={{"layers":[{{"block":"minecraft:bedrock","height":1}}],"biome":"minecraft:plains"}}
generate-structures=false
difficulty=peaceful
gamemode=creative
max-players=100
view-distance=2
simulation-distance=2
""",
            "bukkit.yml": "settings:\n  allow-end: false\n  connection-throttle: -1\n",
            # Paper 26.4 has moved this switch to its own file, where the older ones ignore it.
            "spigot.yml": f"""settings:
  bungeecord: {str(bungee).lower()}
commands:  # Minecraft 26.1 has no other way to let someone type this fast.
  enable-spam-exclusions: true
  spam-exclusions: ["/"]
""",
            "config/paper-global.yml": f"""update-checker:
  enabled: false
proxies:
  bungee-cord:
    enabled: {str(bungee).lower()}
    online-mode: false
  velocity:
    enabled: {str(velocity).lower()}
    online-mode: false
    secret: "{secret if velocity else ""}"
""",
            "plugins/bStats/config.yml": "enabled: false\n",
        }

    def variables(self):
        """One of the servers has its secret from the environment, where Paper looks first."""
        if self.proxy == "velocity" and self.name == "factions":
            return {"PAPER_VELOCITY_SECRET": self.network.forwarding_secret}
        return {}

    @property
    def data(self):
        return self.root / "plugins/CommandPrompterPaper"

    def install(self):
        """Puts everything in place, with what the caller wants to have on every server."""
        options = self.network.options
        for name, text in self.files().items():
            (self.root / name).parent.mkdir(parents=True, exist_ok=True)
            (self.root / name).write_text(text)
        for jar in (options.plugin, options.probe, *options.add_plugin):
            shutil.copy(jar, self.root / "plugins")
        if options.add_files:
            shutil.copytree(options.add_files, self.root, dirs_exist_ok=True)

    async def boot(self):
        """Starts the server in its directory, which keeps its files from one start to the next."""
        jar, start = self.network.jar, len(self.output)
        self.stopping = False
        await self.launch(self.network.options.java, (
            "-Xms256M", "-Xmx1024M", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1",
            *self.no_mojang(),
            "-Dterminal.jline=false", "-Dterminal.ansi=false",
            f"-DbundlerRepoDir={jar.parent / jar.stem}", "-jar", str(jar), "--nogui"),
            self.root, self.log, **self.variables())
        await self.until(lambda: re.search(r"Done \([\d.]+s\)!", self.text(start)),
                         f"end of the start of {self}", STARTUP)

    def no_mojang(self):
        """Sends what the server would ask Mojang to a port where nobody answers."""
        nobody = f"http://{HOST}:{self.network.servers['minigames'].port}"
        return [f"-Dminecraft.api.{service}.host={nobody}"
                for service in ("session", "services", "profiles", "discovery")]

    async def changes(self, file, old, new):
        """Changes one of the plugin's settings as an owner does, and reloads."""
        text = file.read_text()
        expect(text.count(old), 1, f"places with {old!r} in {file.name}")
        file.write_text(text.replace(old, new))
        await self.says("cmdp reload", "Configuration reloaded")

    async def halt(self):
        await halt(self, b"stop")

    async def ask(self, question, player, *more):
        """Asks the probe on this server something about a player who is here."""
        self.asked += 1
        number, start = self.asked, len(self.output)
        line = " ".join(["probe", str(number), question, player.name, *map(str, more)])
        self.process.stdin.write(line.encode() + b"\n")
        facts = await self.until(
            lambda: next((f for f in self.facts(start) if f.pop("re", None) == number), None),
            f"answer to {line!r} on {self}")
        if "error" in facts:
            raise SmokeFailure(f"{line!r} failed on {self}: {facts['error']}")
        if "gone" in facts:
            raise NotHere(f"{line!r}: {player.name} is not on {self}")
        expect(facts.pop("thread"), True, f"answered {line!r} on the player's thread")
        return facts

    def facts(self, start=0):
        """What the probe has said."""
        lines = self.text(start).split("\n")[:-1]
        return [json.loads(line[line.index("] {") + 2:])
                for line in lines if "[SmokeProbe] {" in line]

    async def linked(self, player):
        """Whether the plugin's API says that the player is linked. None if they are not here."""
        try:
            return (await self.ask("linked", player))["linked"]
        except NotHere:
            return None

    def commands(self):
        """The commands that ran here and that no check has expected yet."""
        return [f for f in self.facts() if "ran" in f][self.heard:]

    async def ran(self, line, by):
        """Waits until this command has run here, as this player or the CONSOLE."""
        command = (await self.until(self.commands, f"{line!r} by {by} on {self}"))[0]
        self.heard += 1
        expect((command["ran"], command["by"], command["thread"]), (line, by, True),
               f"command, who ran it, and whether on the right thread, on {self}")

    async def shared_presets(self):
        """The network's presets.json as this server keeps it."""
        file = self.data / "network-presets.json"
        return file.read_bytes() if file.exists() else None

    async def says(self, line, *wanted):
        """Types a line and waits until the reply has all of this in it."""
        return await self.console(line, lambda text: all(part in text for part in wanted))


# ---- The network -----------------------------------------------------------------------------


class Network(Proxy):
    """A proxy with two real servers. What the proxy calls minigames is always down."""

    def __init__(self, options, kind, version, jar, reports, root, logs):
        super().__init__(kind, version, SETUP)
        self.options, self.jar, self.root, self.logs = options, jar, root, logs
        self.looked, self.excused = {}, {}
        self.packet_ids, self.packet_names = {}, {}
        for state in ("configuration", "play"):
            self.packet_ids[state] = {
                name.removeprefix("minecraft:"): packet["protocol_id"]
                for name, packet in reports[state]["serverbound"].items()}
            self.packet_names[state] = {
                packet["protocol_id"]: name.removeprefix("minecraft:")
                for name, packet in reports[state]["clientbound"].items()}
        self.lobby, self.factions = (Paper(self, name, kind) for name in ("lobby", "factions"))
        self.servers = {
            "lobby": self.lobby, "factions": self.factions, "minigames": Paper(self, "minigames")}

    @property
    def real(self):
        return [server for server in self.servers.values() if server.process]

    async def begin(self, proxy_jar):
        root = self.root / "proxy"
        root.mkdir()
        await self.start(
            self.options.java, proxy_jar, self.options.plugin, root, self.logs / "proxy.log")
        for server in (self.lobby, self.factions):
            server.install()
        await asyncio.gather(self.lobby.boot(), self.factions.boot())

    async def end(self):
        """Stops everything properly. What a console says meanwhile counts too."""
        for player in self.clients.values():
            player.leave()
        await asyncio.gather(*(server.halt() for server in self.real if not server.stopping))
        await halt(self, b"end" if self.kind == "bungee" else b"shutdown")

    async def stop(self):
        """Ends whatever still runs, also after a failure."""
        for player in self.clients.values():
            player.leave()
        await asyncio.gather(self.kill(), *(server.kill() for server in self.real))

    # What a part uses.

    @contextlib.contextmanager
    def check(self, name):
        with super().check(name):
            try:
                yield
            except SmokeFailure as error:
                # Often a console says why.
                said = [f"{console} said: {message.splitlines()[0][:300]}"
                        for console in (self, *self.real) for message in self.noise(console)]
                raise SmokeFailure("\n    ".join([str(error), *said[:3]])) from error
            self.expect_silence()

    def noise(self, console):
        """The messages since the last look that a healthy console does not print."""
        text = console.text(self.looked.get(console, 0))
        # Every fourth BungeeCord complains after this that its own log is closed.
        text = text.split("Thank you and goodbye")[0]
        return [message for message in MESSAGE.split(text[:text.rfind("\n") + 1])
                if NOISE.search(message) and not USUAL.search(message)
                and not (self.options.allow and self.options.allow.search(message))]

    def expect_silence(self):
        """No side may have complained, and no command may have run, except as expected."""
        for console in (self, *self.real):
            excused, left = self.excused.pop(console, []), []
            for message in self.noise(console):
                line = message.split("\n")[0]
                if line in excused:
                    excused.remove(line)
                else:
                    left.append(message)
            if left:
                raise SmokeFailure(f"{console} said unexpectedly: {left[0][:600]}"
                                   + (f" (and {len(left) - 1} more)" if left[1:] else ""))
            self.looked[console] = console.output.rfind(b"\n") + 1
        for server in self.real:
            expect(server.commands(), [], f"commands that nobody expected on {server}")

    async def warns(self, console, part):
        """Waits for a warning, which is then no reason to fail."""
        excused = self.excused.setdefault(console, [])

        def said():
            lines = (message.split("\n")[0] for message in self.noise(console))
            return next((line for line in lines if part in line and line not in excused), None)

        excused.append(await self.until(said, f"warning {part!r} from {console}"))
        await asyncio.sleep(QUIET)  # in which the rest of a stack trace arrives

    async def cast_unlinked(self, **places):
        """New players on servers that are not linked."""
        for name, place in places.items():
            player = self.clients[name] = Player(self, name)
            player.server = self.servers[place]
            await player.connect(place)
            await self.eventually(lambda: player.server.linked(player), False)
        return [self.clients[name] for name in places]

    async def cast(self, **places):
        """Puts exactly these players on these servers, with nothing open and an empty chat."""
        for name in set(self.clients) - set(places):
            await self.leaves(self.clients[name])

        async def put(name, place):
            player = self.clients.get(name)
            if not player:
                player = self.clients[name] = Player(self, name)
                await player.connect(place)
            else:
                await player.is_free()
                if player.server.name != place:
                    await player.types(f"server {place}")
            await self.arrives(player, place)
            return player

        players = await asyncio.gather(*(put(*pair) for pair in places.items()))
        for player in players:
            player.chat.clear()
        return players

    async def arrives(self, player, place):
        """Waits until the player is on that server and the proxy knows it."""
        server = self.servers[place]
        await self.eventually(lambda: server.linked(player), True)
        player.server = server

    async def leaves(self, player):
        player.leave()
        del self.clients[player.name]
        await self.eventually(lambda: player.server.linked(player), None)


# ---- The parts -------------------------------------------------------------------------------
#
# Each part puts its own scene together with cast(), so it can also run alone. Only linking comes
# first in every run, because nothing works before it. Alice is the one who uses the menus.


def preset(ident, command, **fields):
    return {"id": ident, "command": command, "execution_policy": "on_complete",
            "execute_as": "console"} | fields


def gate(ident, **fields):
    return {"id": ident, "target": "{0}", "message": "{player} offers {1}."} | fields


PRESETS = {
    "prompts": [
        {"type": "player_ui", "id": "vip", "prompt_text": "Which VIP?",
         "filter": "n;permsmoke.vip;"},
        {"type": "player_ui", "id": "nowhere", "prompt_text": "Who there?",
         "filter": "srvnowhere;"},
        {"type": "server_ui", "id": "where", "prompt_text": "Which one?"},
    ],
    "post_commands": [
        preset("fetch", "send {0} lobby", run_on="proxy"),
        preset("bring", "send Bob lobby", run_on="proxy"),
        preset("there", "record {0.server} {1:upper}", run_on="{0.server}"),
        preset("here", "record {0.uuid}"),
        preset("note", "record note"),
        preset("undo", "record undone", execution_policy="on_cancel"),
    ],
    "approval_gates": [
        gate("offer", on_deny={
            "command": "send {0} lobby", "execute_as": "console", "run_on": "proxy"}),
        gate("hurry", timeout=2),
        gate("typed", network=True),
    ],
}
SETUP = Setup(presets=json.dumps(PRESETS).encode(), config="""
groups: { games: [factions, minigames] }
servers:
  lobby: { name: "<green>The Lobby", icon: NETHER_STAR }
""")

@checks(2, bungee=2)
async def linking(network):
    """What the owner has to do, and what each side says until it is done."""
    lobby, factions = network.lobby, network.factions
    secret = "network.key" if network.kind == "bungee" else None

    with network.check("starts, and says nothing but what the owner has to do"):
        if secret:
            await network.warns(network, "Copy plugins/CommandPrompter/network.key to")
        await network.expect_status(lobby="nobody there, cannot check")
        await lobby.says("cmdp doctor", "nobody is online, cannot check")
    if secret:
        alice, _ = await network.cast_unlinked(Alice="lobby", Bob="factions")
        with network.check("without the key, both sides say what to do"):
            for server in (lobby, factions):
                await network.warns(server, "there is no network key here. Copy network.key")
                await server.says("cmdp doctor", "wrong or missing key. Copy network.key")
            await network.expect_status(
                lobby="wrong or missing key", factions="wrong or missing key")
        with network.check("until then, a server works on its own"):
            expect((await alice.opens("visit <p:n:Who?>", "Who?")).heads(), {"Alice": []})
            await alice.clicks("Alice")
            await lobby.ran("visit Alice", "Alice")
        for server in (lobby, factions):
            shutil.copy(network.data / secret, server.data)
            await server.says("cmdp reload", "Configuration reloaded")
    else:
        # Paper copies the secret from the environment into its file, unless it may not write to
        # it. The plugin has to find the right one then too.
        await factions.changes(factions.root / "config/paper-global.yml",
                               network.forwarding_secret, "another secret")
    await network.cast(Alice="lobby", Bob="factions")
    with network.check("links, and both sides say so"):
        for server in (lobby, factions):
            await network.eventually(server.shared_presets, network.presets)
        await network.expect_status(lobby="linked", factions="linked")
        for server in (lobby, factions):
            await server.says(
                "cmdp doctor", "Network linked", "Shared presets from the proxy are in use")


@checks(11)
async def menus(network):
    """The player menu with players of the other server."""
    lobby, factions = network.lobby, network.factions
    alice, bob, _ = await network.cast(Alice="lobby", Bob="factions", Cleo="lobby")

    with network.check("shows players of both servers with name, server and skin"):
        menu = await alice.opens("visit <p:n:Who?>", "Who?")
        expect(menu.heads(), {"Alice": ["lobby"], "Bob": ["factions"], "Cleo": ["lobby"]})
        for name in menu.heads():
            expect(menu.skin(name), skin_of(name), f"skin of {name}")
        expect(menu.slots[menu.slot("Next")]["lore"], ["1/1"], "page number")
    with network.check("a click answers with the player's name"):
        await alice.clicks("Bob")
        await lobby.ran("visit Bob", "Alice")
        await alice.reads("visit Bob")
    with network.check("a command of this server lists this server"):
        menu = await alice.opens("visit <p:s:Who?>", "Who?")
        expect(menu.heads(), {"Cleo": []})
        await alice.closes()
        await alice.reads("Prompt cancelled")
    with network.check("searches through the network, and shows everyone again"):
        await alice.opens("visit <p:n:Who?>", "Who?")
        await alice.clicks("Search")
        await alice.menu("Player Search")
        await alice.send("rename_item", string("fact"))
        await network.eventually(lambda: alice.finds("Player Search", "fact"), True)
        await alice.clicks("fact")
        await network.eventually(lambda: alice.heads("Who?"), {"Bob": ["factions"]})
        await alice.clicks("Clear search")
        await network.eventually(
            lambda: alice.heads("Who?"),
            {"Alice": ["lobby"], "Bob": ["factions"], "Cleo": ["lobby"]})
        await alice.closes()
    with network.check("filters by server, by group and by this server"):
        for tag, wanted in (("srvfactions;", {"Bob": ["factions"]}),
                            ("srvgames;", {"Bob": ["factions"]}),
                            ("srvlobby;s", {"Cleo": ["lobby"]})):
            expect((await alice.opens(f"visit <p:{tag}:Who?>", "Who?")).heads(), wanted, tag)
            await alice.closes()
        menu = await alice.opens("server <p:srv;:Who?>", "Who?")
        expect(menu.heads(), {"Alice": [], "Cleo": []})
        await alice.closes()
    with network.check("filters by permission in a preset, but not in a typed tag"):
        await factions.ask("grant", bob, "smoke.vip", "true")
        expect((await alice.opens("visit <@vip>", "Which VIP?")).heads(), {"Bob": ["factions"]})
        await alice.closes()
        await alice.types("visit <p:n;permsmoke.vip;:Who?>")
        await alice.reads("You cannot use perm in a filter you type")
        await factions.ask("grant", bob, "smoke.vip", "false")
    with network.check("a modified client cannot take its player out of the lists"):
        # It says that it does not listen to the plugin's channel, so Paper sends nothing on it.
        await bob.send("custom_payload", string("minecraft:unregister") + CHANNEL.encode())
        await alice.opens("visit <p:srvfactions;:Who?>", "Who?")
        await alice.clicks("Bob")
        await lobby.ran("visit Bob", "Alice")
        # From now on the proxy does not tell the next server either that anyone listens.
        await bob.types("server lobby")
        await network.arrives(bob, "lobby")
        menu = await alice.opens("visit <p:n;s:Who?>", "Who?")
        expect(menu.heads(), {"Bob": ["lobby"], "Cleo": ["lobby"]})
        await alice.closes()
        await bob.types("server factions")
        await network.arrives(bob, "factions")
    with network.check("explains a server that does not exist"):
        await alice.types("visit <@nowhere>")
        await alice.reads("There is no server or group named nowhere")
        await network.warns(lobby, "names 'nowhere', which is neither a server nor a group")
    with network.check("refuses a click on someone who has just moved, and refreshes"):
        await alice.opens("visit <p:srvfactions;:Who?>", "Who?")
        await bob.types("server lobby")
        await network.arrives(bob, "lobby")
        await alice.clicks("Bob")
        await network.eventually(lambda: alice.heads("Who?"), {})
        await alice.closes()
    with network.check("a client that stops reading cannot keep its player from being picked"):
        bob.reading.clear()
        await lobby.ask("flood", bob)
        # The proxy hears nothing of what the server says over this connection any more.
        expect(await lobby.ask("find", bob, "alice"), {"reason": "NO_ANSWER"})
        await alice.opens("visit <p:n;s:Who?>", "Who?")
        await alice.picks("Bob")
        await lobby.ran("visit Bob", "Alice")
        bob.reading.set()
    with network.check("refuses a click on someone who has just left, and refreshes"):
        await alice.opens("visit <p:n;s:Who?>", "Who?")
        await network.leaves(bob)
        await alice.clicks("Bob")
        await network.eventually(lambda: alice.heads("Who?"), {"Cleo": ["lobby"]})
        await alice.picks("Cleo")
        await lobby.ran("visit Cleo", "Alice")


@checks(2)
async def crowd(network):
    """A second page, with real connections."""
    names = [f"Player{number:02}" for number in range(47)]
    alice, *_ = await network.cast(Alice="lobby", **dict.fromkeys(names, "factions"))

    with network.check("shows a full page of 45 players of another server"):
        menu = await alice.opens("visit <p:srvfactions;:Who?>", "Who?")
        expect(menu.heads(), dict.fromkeys(names[:45], ["factions"]))
        expect(menu.slots[menu.slot("Next")]["lore"], ["1/2"], "page number")
        for name in names[:45]:
            expect(menu.skin(name), skin_of(name), f"skin of {name}")
    with network.check("goes on to the next page, where a click counts too"):
        await alice.clicks("Next")
        await network.eventually(
            lambda: alice.heads("Who?"), dict.fromkeys(names[45:], ["factions"]))
        await alice.picks(names[46])
        await network.lobby.ran(f"visit {names[46]}", "Alice")


@checks(5)
async def servers(network):
    """The server picker and the drop-down in a dialog."""
    alice, _ = await network.cast(Alice="lobby", Bob="factions")

    with network.check("lists the servers as the owner wants, with who is there"):
        menu = await alice.opens("server <srv:Where to?>", "Where to?")
        found = [(item["name"], item["item"], item["lore"])
                 for slot, item in sorted(menu.slots.items()) if slot < 45]
        expect(found, [("The Lobby", "NETHER_STAR", ["You are here", "1 online"]),
                       ("factions", "COMPASS", ["1 online"]),
                       ("minigames", "COMPASS", ["Offline"])])
    with network.check("a click takes the player there"):
        await alice.clicks("factions")
        await network.arrives(alice, "factions")
    with network.check("a server that is down can be picked, and the player stays"):
        await alice.opens("server <@where>", "Which one?")
        await alice.clicks("minigames")
        await alice.reads({"velocity": "Unable to connect you to minigames",
                           "bungee": "Could not connect"}[network.kind])
        if network.kind == "velocity":
            await network.warns(network, "unable to connect to server minigames")
        expect(await network.factions.linked(alice), True, "Alice is still on factions")
    with network.check("offers the same servers in a dialog"):
        await alice.types("server <d:server:Where to?>")
        field = await alice.form()
        expect([option["id"] for option in field["options"]], ["lobby", "factions", "minigames"])
        await alice.answers("Confirm", answer="lobby")
        await network.arrives(alice, "lobby")
    with network.check("works in a command of the server"):
        await alice.opens("visit <srv:Where?>", "Where?")
        await alice.clicks("factions")
        await network.lobby.ran("visit factions", "Alice")


@checks(9)
async def commands(network):
    """Which side runs a finished command."""
    lobby = network.lobby
    alice, _ = await network.cast(Alice="lobby", Bob="factions")
    refusal = {"velocity": "Expected whitespace", "bungee": "does not exist"}[network.kind]

    with network.check("in a command of the proxy, lists the network without being told"):
        menu = await alice.opens("server <p:Who?>", "Who?")
        expect(menu.heads(), {"Alice": ["lobby"], "Bob": ["factions"]})
        await alice.closes()
        await alice.reads("Prompt cancelled")
    with network.check("a finished command of the proxy runs there and not here as well"):
        await alice.opens("server <srv:Where to?>", "Where to?")
        await alice.clicks("The Lobby")
        await alice.reads("already connected")
        await asyncio.sleep(QUIET)
        expect([text for text in map(plain, alice.chat) if text != "server lobby"], [],
               "more messages")
    with network.check("a plain command of the proxy works as before"):
        await alice.types("server factions")
        await network.arrives(alice, "factions")
        await alice.types("server lobby")
        await network.arrives(alice, "lobby")
    with network.check("what belongs to such a command still runs here if this server is slow"):
        await alice.opens("server <srv:Where to?> <!@note> <!@note> <!record last>", "Where to?")
        await lobby.ask("busy", alice, 90)
        await alice.clicks("factions")
        for line, by in (("note", "CONSOLE"), ("note", "CONSOLE"), ("last", "Alice")):
            await lobby.ran(f"record {line}", by)
        await network.arrives(alice, "factions")
        await alice.types("server lobby")
        await network.arrives(alice, "lobby")
    with network.check("a line that is no prompt goes back and runs once"):
        alice.chat.clear()
        await alice.types("server <red>nowhere")
        await alice.reads(refusal)
        await asyncio.sleep(QUIET)
        expect([plain(message) for message in alice.chat], [], "more messages")
    with network.check("a command that a menu starts runs on the proxy if the owner allows it"):
        await lobby.ask("chat", alice, "/server <srv:Where to?>")
        await alice.menu("Where to?")
        await alice.clicks("factions")
        await network.arrives(alice, "factions")
        await alice.types("server lobby")
        await network.arrives(alice, "lobby")
    with network.check("and otherwise nowhere, and the console says what to allow"):
        await network.reload(config=SETUP.config + "menu-commands: []\n")
        await lobby.ask("chat", alice, "/server <srv:Where to?>")
        await alice.menu("Where to?")
        await alice.clicks("factions")
        await alice.reads("The proxy refused this command")
        await network.warns(lobby, "if you add server to menu-commands")
        await network.reload(config=SETUP.config)
    with network.check("a server command takes an answer from the chat"):
        await alice.types("visit <What?>")
        await alice.reads("What?")
        await alice.says("two words")
        await lobby.ran("visit two words", "Alice")
    with network.check("a command with a signature, as a client sends /msg, can have a tag"):
        await alice.signs("msg <p:s;n:Who?> hello")
        await alice.menu("Who?")
        await alice.clicks("Bob")
        await alice.reads("argument.entity.notfound.player")


@checks(8)
async def following(network):
    """-follow: Alice goes to Bob's server, and the command runs there."""
    lobby, factions = network.lobby, network.factions
    alice, bob = await network.cast(Alice="lobby", Bob="factions")
    typed = "visit <p:n;s:Who? -follow> <!@undo>"

    with network.check("takes the player along and runs the command there"):
        await alice.opens(typed, "Who?")
        await alice.clicks("Bob")
        await factions.ran("visit Bob", "Alice")
        await network.arrives(alice, "factions")
        await alice.reads("visit Bob")
    with network.check("runs at once if both are on the same server"):
        await alice.opens(typed, "Who?")
        await alice.clicks("Bob")
        await factions.ran("visit Bob", "Alice")
    with network.check("post-commands with run_on wait until the command has run there"):
        await network.cast(Alice="lobby", Bob="factions")
        await alice.opens("visit <p:n;s:Who? -follow> <!@fetch>", "Who?")
        await alice.clicks("Bob")
        await factions.ran("visit Bob", "Alice")
        await network.arrives(bob, "lobby")
        await network.arrives(alice, "factions")
    with network.check("stays if the other server turns the player away"):
        await network.cast(Alice="lobby", Bob="factions")
        await factions.says("whitelist add Bob", "Added Bob")
        await factions.says("whitelist on", "now turned on")
        await alice.opens(typed, "Who?")
        await alice.clicks("Bob")
        await alice.reads("You could not join the other server")
        await lobby.ran("record undone", "CONSOLE")
        await factions.says("whitelist off", "now turned off")
        expect(await lobby.linked(alice), True, "Alice is still on lobby")
    with network.check("stays if the picked player leaves meanwhile"):
        await alice.opens("visit <p:n;s:Who? -follow> <What?> <!@undo>", "Who?")
        await alice.clicks("Bob")
        await alice.reads("What?")
        await network.leaves(bob)
        await alice.says("gold")
        await alice.reads("The player you picked is no longer there")
        await lobby.ran("record undone", "CONSOLE")
    with network.check("refuses it in a command of the proxy"):
        await alice.types("server <p:Who? -follow>")
        await alice.reads("A command of the proxy cannot take you to another player")
        await network.warns(lobby, "-follow does not work in a command of the proxy")
    with network.check("refuses a post-command that could only run here"):
        await alice.types("visit <p:n:Who? -follow> <!@here>")
        await alice.reads("a part of it can only run here")
        await network.warns(lobby, "every on_complete command needs a run_on")
    with network.check("no command ran on two servers"):
        await asyncio.sleep(QUIET)


@checks(8)
async def approvals(network):
    """Alice asks Bob, who is on the other server."""
    lobby, factions = network.lobby, network.factions
    alice, bob = await network.cast(Alice="lobby", Bob="factions")

    async def offer(ident, who="<p:n;s:Who?>"):
        await alice.types(f"gift {who} <What?> <!gate:@{ident}> <!@undo>")
        if who.startswith("<p"):
            await alice.menu("Who?")
            await alice.clicks("Bob")
        else:
            await alice.reads("Name?")
            await alice.says("Bob")
        await alice.reads("What?")
        await alice.says("gold")
        return await bob.reads("Alice offers gold.")

    with network.check("asks on the other server, and a click on yes runs the command"):
        question = await offer("offer")
        expect_in("Request from Alice on lobby:", plain(question))
        await bob.presses("Approve", question)
        await lobby.ran("gift Bob gold", "Alice")
    with network.check("a gate for the network also finds a player who was only typed"):
        question = await offer("typed", "<Name?>")
        await bob.types("cmdp approve")
        await lobby.ran("gift Bob gold", "Alice")
    with network.check("no answer counts as no"):
        await offer("hurry")
        await bob.reads("The approval request from Alice is no longer open")
        await lobby.ran("record undone", "CONSOLE")
    with network.check("asks again after a change of servers, and only the new buttons count"):
        old = await offer("offer")
        await bob.types("server lobby")
        await network.arrives(bob, "lobby")
        new = await bob.reads("Alice offers gold.")
        await bob.presses("Approve", old)
        await network.warns(lobby, "Approval response rejected")
        expect(lobby.commands(), [], "commands after a click on an old button")
        await bob.presses("Approve", new)
        await lobby.ran("gift Bob gold", "Alice")
    with network.check("the one who asks can withdraw the question"):
        await network.cast(Alice="lobby", Bob="factions")
        question = await offer("offer")
        await alice.types("cmdp cancel")
        await alice.reads("Your command was withdrawn")
        await bob.reads("The approval request from Alice is no longer open")
        await lobby.ran("record undone", "CONSOLE")
        await bob.presses("Approve", question)
        await network.warns(factions, "Approval response rejected")
    with network.check("a question ends when the one who asks leaves"):
        await offer("offer")
        await network.leaves(alice)
        await bob.reads("The approval request from Alice is no longer open")
    alice, bob = await network.cast(Alice="lobby", Bob="factions")
    with network.check("a no is told to the asking server, which runs on_deny on the proxy"):
        await bob.presses("Deny", await offer("offer"))
        await network.arrives(bob, "lobby")
        await lobby.ran("record undone", "CONSOLE")
    with network.check("asks on this server as before"):
        question = await offer("offer")
        if "on lobby" in plain(question):
            raise SmokeFailure("asked as if from another server")
        await bob.presses("Approve", question)
        await lobby.ran("gift Bob gold", "Alice")


@checks(6)
async def shared(network):
    """The presets.json of the network, and where its commands run."""
    lobby, factions = network.lobby, network.factions
    alice, bob = await network.cast(Alice="lobby", Bob="factions")

    async def gift(after):
        await alice.opens(f"gift <p:n;s:Who?> <What?> {after}", "Who?")
        await alice.clicks("Bob")
        await alice.reads("What?")
        await alice.says("gold")
        await lobby.ran("gift Bob gold", "Alice")

    with network.check("runs one command here and one on the picked player's server"):
        await gift("<!@there> <!@here>")
        await lobby.ran(f"record {id_of('Bob')}", "CONSOLE")
        await factions.ran("record factions GOLD", "CONSOLE")
    with network.check("runs one on the proxy"):
        await gift("<!@fetch>")
        await network.arrives(bob, "lobby")
    with network.check("still runs it after the command has moved the player"):
        await network.cast(Alice="lobby", Bob="factions")
        await alice.opens("server <srv:Where to?> <!@bring>", "Where to?")
        await alice.clicks("factions")
        await network.arrives(alice, "factions")
        await network.arrives(bob, "lobby")
    with network.check("a reload hands out a new file"):
        old = network.presets
        new = json.dumps(PRESETS | {"post_commands": [preset("fresh", "record fresh")]}).encode()
        await network.reload(presets=new)
        await network.eventually(factions.shared_presets, new)
        await alice.types("visit Bob <What?> <!@fresh>")
        await alice.reads("What?")
        await alice.says("gold")
        await factions.ran("visit Bob gold", "Alice")
        await factions.ran("record fresh", "CONSOLE")
    with network.check("a broken file is refused and the last good one stays in use"):
        await network.expect_reload_refused("not valid JSON", "presets.json", presets=b"{")
        await alice.types("visit Bob <What?> <!@fresh>")
        await alice.reads("What?")
        await alice.says("gold")
        await factions.ran("visit Bob gold", "Alice")
        await factions.ran("record fresh", "CONSOLE")
        await network.reload(presets=old)
        for server in (lobby, factions):
            await network.eventually(server.shared_presets, old)
    with network.check("a mistake that only the servers find stops no command either"):
        slip = PRESETS | {"prompts": [{"type": "chatt", "id": "x", "prompt_text": "What?"}]}
        await network.reload(presets=json.dumps(slip).encode())
        for server in (lobby, factions):
            await network.warns(network, f"{server} cannot use the shared presets: ")
            await network.warns(server, "The shared presets of the network are not used")
        await alice.opens("visit <p:n;s:Who?> <What?> <!@there>", "Who?")
        await alice.clicks("Bob")
        await alice.reads("What?")
        await alice.says("gold")
        await factions.ran("visit Bob gold", "Alice")
        await lobby.ran("record lobby GOLD", "CONSOLE")
        await network.reload(presets=old)


@checks(3)
async def api(network):
    """What other plugins are told. The answers come on the thread of the player."""
    alice, bob = await network.cast(Alice="lobby", Bob="factions")
    found = {"id": str(id_of("Bob")), "name": "Bob", "server": "factions"}

    with network.check("finds a player of another server"):
        expect(await network.lobby.ask("find", alice, "bob"), {"found": [found]})
        expect(await network.lobby.ask("find", alice, "nobody"), {"found": []})
    with network.check("lists the players of the network"):
        page = await network.lobby.ask("players", alice, "n;s", "-")
        expect(page, {"players": [found], "total": 1, "silent": []})
        page = await network.lobby.ask("players", alice, "srvfactions;", "nobody")
        expect(page, {"players": [], "total": 0, "silent": []})
    with network.check("says why it cannot list a server"):
        reply = await network.lobby.ask("players", alice, "srvnowhere;", "-")
        expect(reply, {"reason": "UNKNOWN_SERVER"})


@checks(6)
async def trouble(network):
    """Things that break in the middle."""
    lobby, factions = network.lobby, network.factions
    alice, bob = await network.cast(Alice="lobby", Bob="factions")

    with network.check("a prompt that is open during a reload of the proxy part still finishes"):
        await alice.opens("server <srv:Where to?>", "Where to?")
        await network.reload()
        await alice.clicks("factions")
        await network.arrives(alice, "factions")
    await network.cast(Alice="lobby", Bob="factions")
    with network.check("a command whose go-ahead gets lost counts neither as done nor as cancelled"):
        await alice.types("server <Where to?> <!@note> <!@undo>")
        await alice.reads("Where to?")
        alice.reading.clear()
        await lobby.ask("flood", alice)
        await alice.says("nowhere")
        await asyncio.sleep(QUIET)
        await lobby.ask("flood", alice)
        # The finished command is between the two. Its go-ahead comes after them.
        alice.reading.set()
        await network.until(lambda: len(alice.chat) > 640, "end of the first flood")
        alice.reading.clear()
        await asyncio.sleep(QUIET)
        await alice.types("server factions")
        await network.eventually(lambda: lobby.linked(alice), None)
        alice.reading.set()
        await network.arrives(alice, "factions")
        expect([text for text in map(plain, alice.chat) if "does not exist" in text], [],
               "answers to the command")
    alice, bob = await network.cast(Alice="lobby", Bob="factions")
    with network.check("a reload of the proxy part ends an open question"):
        await alice.opens("gift <p:n;s:Who?> <What?> <!gate:@offer> <!@undo>", "Who?")
        await alice.clicks("Bob")
        await alice.reads("What?")
        await alice.says("gold")
        await bob.reads("Alice offers gold.")
        await network.reload()
        await bob.reads("The approval request from Alice is no longer open")
        # A question that nobody can answer any more counts as denied.
        await lobby.ran("record undone", "CONSOLE")
        await network.arrives(bob, "lobby")
    alice, bob = await network.cast(Alice="lobby", Bob="factions")
    with network.check("a player who leaves with an open menu can start again"):
        await alice.opens("visit <p:n:Who?>", "Who?")
        await network.leaves(alice)
        alice, bob = await network.cast(Alice="lobby", Bob="factions")
        menu = await alice.opens("visit <p:n:Who?>", "Who?")
        expect(menu.heads(), {"Alice": ["lobby"], "Bob": ["factions"]})
        await alice.closes()
    with network.check("a server that is switched off takes its players out of every list"):
        config = factions.data / "config.yml"
        on, off = (f"this server on its own.\n  Enabled: {value}" for value in ("true", "false"))
        await factions.changes(config, on, off)
        await network.expect_status(factions="switched off in its config.yml")
        await factions.says("cmdp doctor", "Network: switched off")
        expect((await alice.opens("visit <p:n:Who?>", "Who?")).heads(), {"Alice": ["lobby"]})
        await alice.closes()
        expect((await bob.opens("visit <p:n:Who?>", "Who?")).heads(), {"Bob": []})
        await bob.closes()
        await factions.changes(config, off, on)
        await network.expect_status(factions="linked")
    with network.check("when a server dies, a question follows the player to the next one"):
        await alice.opens("gift <p:n;s:Who?> <What?> <!gate:@offer>", "Who?")
        await alice.clicks("Bob")
        await alice.reads("What?")
        await alice.says("gold")
        await bob.reads("Alice offers gold.")
        await factions.kill()
        # The proxy moves everyone who was there to the first server.
        await network.arrives(bob, "lobby")
        await bob.presses("Approve", await bob.reads("Alice offers gold."))
        await lobby.ran("gift Bob gold", "Alice")
        menu = await alice.opens("visit <srv:Where?>", "Where?")
        expect(menu.slots[menu.slot("factions")]["lore"], ["Offline"])
        await alice.closes()


@checks(3)
async def restarts(network):
    """The other server starts again: without the plugin, and without the right key."""
    lobby, factions = network.lobby, network.factions
    alice, = await network.cast(Alice="lobby")
    jar = factions.root / "plugins" / network.options.plugin.name
    key = factions.data / "network.key"

    with network.check("leaves out a server without the plugin, whose proxy commands still work"):
        await factions.kill()
        jar.unlink()
        await factions.boot()
        bob, = await network.cast_unlinked(Bob="factions")
        await network.expect_status(factions=re.escape("no answer (plugin missing?)"))
        expect((await alice.opens("visit <p:n:Who?>", "Who?")).heads(), {"Alice": ["lobby"]})
        await alice.closes()
        await bob.types("server lobby")
        await network.arrives(bob, "lobby")
    with network.check("starts with the presets of the network before it can reach the proxy"):
        await network.leaves(bob)
        await factions.halt()
        shutil.copy(network.options.plugin, jar)
        key.write_text("not the key")
        await factions.boot()
        bob, = await network.cast_unlinked(Bob="factions")
        await network.warns(factions, "the network key differs. Copy network.key")
        await bob.types("visit <What?> <!@note>")
        await bob.reads("What?")
        await bob.says("gold")
        await factions.ran("visit gold", "Bob")
        await factions.ran("record note", "CONSOLE")
    with network.check("links as soon as the key is right"):
        if network.kind == "bungee":
            shutil.copy(network.data / "network.key", key)
        else:
            key.unlink()
        await factions.says("cmdp reload", "Configuration reloaded")
        await network.arrives(bob, "factions")
        menu = await alice.opens("visit <p:n;s:Who?>", "Who?")
        expect(menu.heads(), {"Bob": ["factions"]})
        await alice.closes()


@checks(6)
async def alone(network):
    """A server that no proxy stands in front of."""
    server = Paper(network, "alone")
    network.servers["alone"] = server
    server.install()
    await server.boot()
    players = []
    for name in ("Dora", "Emil"):
        player = network.clients[name] = Player(network, name, listens=True)
        player.server = server
        await player.connect("alone", server.port)
        await network.eventually(lambda: server.linked(player), False)
        players.append(player)
    dora, emil = players

    with network.check("says that no proxy has answered"):
        await server.says("cmdp doctor", "Network: no answer from a proxy")
    with network.check("n lists the players of this server"):
        menu = await dora.opens("visit <p:n;s:Who?>", "Who?")
        expect(menu.heads(), {"Emil": []})
        expect(menu.skin("Emil"), skin_of("Emil"), "skin of Emil")
        await dora.clicks("Emil")
        await server.ran("visit Emil", "Dora")
    with network.check("-follow just runs the command"):
        await dora.opens("visit <p:s:Who? -follow>", "Who?")
        await dora.clicks("Emil")
        await server.ran("visit Emil", "Dora")
    with network.check("explains what needs a proxy"):
        await dora.types("visit <p:srvlobby;:Who?>")
        await dora.reads("Players of other servers cannot be listed here")
        await dora.types("visit <srv:Where?>")
        await dora.reads("The servers cannot be listed here")
    with network.check("the API answers for this server"):
        me = {"id": str(id_of("Emil")), "name": "Emil", "server": ""}
        expect(await server.ask("find", dora, "emil"), {"found": [me]})
        found = await server.ask("players", dora, "n;s", "-")
        expect((found["players"], found["total"]), ([me], 1))
        expect(await server.ask("players", dora, "srvlobby;", "-"), {"reason": "NO_PROXY"})
    with network.check("never says anything on the channel of the network"):
        expect((dora.leaked, emil.leaked), ([], []), "messages")
    for player in players:
        await network.leaves(player)
    await server.halt()


# ---- Running them ----------------------------------------------------------------------------

# The Paper builds are those of paperSmoke. A unit test compares them with prompt-paper's build.
SOFTWARE = {
    ("paper", "26.1.2"): (74, "1d70b1dab9cf4a6de615209a536f3a45a2186240253c428213ce2188ab95e5f7"),
    ("paper", "26.2"): (92, "059d00bbce0fa1707739618b3276f5c80b9655dc0f964306fa799a9c7cb01cc2"),
    ("paper", "26.3"): (134, "16c5494aed1015de4e7c6e5aefece74e0b398f733bd3fcd8975c820598c19bca"),
    ("paper", "26.4.1"): (81, "4fb4350f1b0f19aab3b0f0467b7f0c2607b2d14f4b2920b8605eef35b2c28e20"),
    ("folia", "26.1.2"): (8, "607afd1c3320008e1ffd2eaee6780ace4419d5f8c527b75e79f259be79ebf57b"),
    ("folia", "26.3"): (31, "c6c4db65d72cad13f3c6b3ebb994298c787db4b71e849ce44153876b349a086e"),
}
# These run only if a word asks for them. Folia does not care which proxy is in front of it.
ON_REQUEST = [("bungee", "26.1.2", "folia"), ("velocity", "26.3", "folia")]
# In this order. After trouble, factions is down.
PARTS = [linking, menus, servers, commands, following, approvals, shared, api, crowd, trouble,
         restarts, alone]
# These start servers again or need many players, and say the same on every version.
SLOW_PARTS = {
    crowd: [("velocity", "26.4.1", "paper")],
    restarts: [("velocity", "26.3", "paper"), ("bungee", "26.4.1", "paper"),
               ("velocity", "26.1.2", "folia")],
    alone: [("velocity", "26.2", "paper"), ("bungee", "26.3", "folia")],
}


def server_pin(software, version):
    build, checksum = SOFTWARE[software, version]
    name = f"{software}-{version}-{build}.jar"
    return Pin(name, checksum, f"https://fill-data.papermc.io/v1/objects/{checksum}/{name}")


def selected(words):
    """The networks that match, and the parts to run on each. A word can name either.

    A part that is named runs on every one of the networks.
    """
    names = [part.__name__ for part in PARTS]
    wanted = [word for word in words if word in names]
    rest = [word for word in words if word not in names]
    networks = [(kind, version, software) for software, version in SOFTWARE for kind in PROXIES]
    networks = [network for network in networks
                if all(word in network for word in rest) and (rest or network not in ON_REQUEST)]
    if not networks:
        raise SmokeFailure(f"No network matches {' '.join(rest)}")

    def runs(part, network):
        if wanted:
            return part is linking or part.__name__ in wanted
        return network in SLOW_PARTS.get(part, [network])

    return {network: [part for part in PARTS if runs(part, network)] for network in networks}


async def run_java(options, *command):
    """Runs something that ends by itself. Returns the packet ids, if it has written them."""
    with tempfile.TemporaryDirectory(prefix="commandprompter-java-") as temp:
        process = await asyncio.create_subprocess_exec(
            options.java, f"-Djava.io.tmpdir={temp}", "-Xmx1024M", *map(str, command), cwd=temp,
            stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT)
        try:
            output, _ = await process.communicate()
        finally:
            if process.returncode is None:
                process.kill()
        if process.returncode:
            raise SmokeFailure(f"{command[-1]} failed:\n{output.decode(errors='replace')[-2000:]}")
        found = Path(temp) / "generated/reports/packets.json"
        return found.read_text() if found.exists() else None


async def prepare(options, software, version):
    """The patched server and the ids of its packets, which vanilla itself writes down."""
    jar = pinned_jar(server_pin(software, version), options.servers, options.offline).resolve()
    files = jar.parent / jar.stem
    if not list(files.glob("versions/*/*.jar")):
        print(f"Preparing {jar.name}", flush=True)
        await run_java(options, "-Dpaperclip.patchonly=true", f"-DbundlerRepoDir={files}",
                       "-jar", jar)
    reports = files / "packets.json"
    if not reports.is_file():
        vanilla = files / f"cache/mojang_{version}.jar"
        found = await run_java(options, "-DbundlerMainClass=net.minecraft.data.Main",
                               "-jar", vanilla, "--reports")
        part = reports.with_suffix(".part")
        part.write_text(found)
        part.replace(reports)
    return jar, json.loads(reports.read_text())


async def run_network(options, proxies, prepared, parts, kind, version, software):
    """Runs the parts on a network of its own and returns the number of checks that passed."""
    logs = options.logs / f"{kind}-{software}-{version}"
    shutil.rmtree(logs, ignore_errors=True)
    logs.mkdir(parents=True)
    with tempfile.TemporaryDirectory(prefix="commandprompter-network-") as temp:
        network = Network(options, kind, version, *prepared, Path(temp), logs)
        doing = "start"
        try:
            await network.begin(proxies[kind])
            for part in parts:
                doing = part.__name__
                began = time.monotonic()
                await exercise(network, [part])
                if options.times:
                    print(f"{doing}: {time.monotonic() - began:.1f} s", flush=True)
            doing = "stop"
            await network.end()
            network.expect_silence()
        except Exception as error:
            raise SmokeFailure(f"{doing}: {reason(error)}") from error
        finally:
            await network.stop()
    return len(network.passed)


async def run_networks(options):
    """Returns whether every network passed."""
    stop_on_signals()
    check_plugin(options.plugin)
    networks = selected(options.only)
    proxies = {kind: pinned_jar(PROXIES[kind], options.proxies, options.offline).resolve()
               for kind in dict.fromkeys(kind for kind, _, _ in networks)}
    prepared = {}
    for _, version, software in networks:
        if (software, version) not in prepared:
            prepared[software, version] = await prepare(options, software, version)
    print(f"Testing {options.plugin.name}: {len(networks)} networks, {options.at_once} at once",
          flush=True)

    began = time.monotonic()
    failures = await run_all(
        list(networks),
        lambda kind, version, software: run_network(
            options, proxies, prepared[software, version], networks[kind, version, software],
            kind, version, software),
        options.at_once, options.limit)
    for (kind, version, software), why in failures.items():
        logs = options.logs / f"{kind}-{software}-{version}"
        print(f"\n{label(kind, version, software)}\n  {why}\n  Consoles: {logs}", file=sys.stderr)
        for log in sorted(logs.glob("*.log")):
            with log.open(errors="replace") as console:
                print("".join(f"  {log.stem} | {line}" for line in deque(console, 12)),
                      file=sys.stderr)
    passed = len(networks) - len(failures)
    print(f"{passed} of {len(networks)} passed in {time.monotonic() - began:.0f} s", flush=True)
    return not failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--probe", type=Path, default=PROBE,
                        help="the jar of :prompt-paper:probeJar")
    parser.add_argument("--logs", type=Path, required=True)
    parser.add_argument("--servers", type=Path, default=CACHES / "paper-smoke",
                        help="where the servers are kept")
    parser.add_argument("--proxies", type=Path, default=CACHES / "proxy-smoke",
                        help="where the proxies are kept")
    parser.add_argument("--offline", action="store_true", help="never download anything")
    parser.add_argument("--at-once", type=int, default=2, help="networks at the same time")
    parser.add_argument("--limit", type=int, default=RUN_LIMIT, help="seconds for the whole run")
    parser.add_argument("--times", action="store_true", help="say how long each part takes")
    parser.add_argument("--add-plugin", type=Path, action="append", default=[], metavar="JAR",
                        help="another plugin for every server, can be repeated")
    parser.add_argument("--add-files", type=Path, metavar="DIRECTORY",
                        help="files for every server's directory, such as plugins/X/config.yml")
    parser.add_argument("--allow", type=re.compile, metavar="REGEX",
                        help="messages of other plugins that are no reason to fail")
    parser.add_argument("only", nargs="*", help="such as: velocity folia 26.3 following")
    options = parser.parse_args()
    if sys.version_info < (3, 11):
        parser.error("Python 3.11 or newer is required")
    if os.environ.get("PAPER_SMOKE_EULA") != "true":
        parser.error("Live servers require PAPER_SMOKE_EULA=true (see docs/network-smoke.md)")
    for name in ("plugin", "probe", "logs", "servers", "proxies"):
        setattr(options, name, getattr(options, name).resolve())
    try:
        passed = asyncio.run(run_networks(options))
    except (OSError, BadZipFile, SmokeFailure) as error:
        parser.exit(1, f"Network smoke failed: {error}\n")
    except asyncio.CancelledError:
        parser.exit(1, "Network smoke was cancelled\n")
    if not passed:
        parser.exit(1, "Network smoke failed\n")


if __name__ == "__main__":
    main()
