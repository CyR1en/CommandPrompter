"""Run packaged CommandPrompter on disposable, loopback-only Velocity and BungeeCord proxies.

The proxies are real. The players and the Paper servers are simulated here, so this proves what the
proxy decides and sends, not what a screen looks like. See docs/proxy-smoke.md.
"""

import argparse
import asyncio
from collections import deque, namedtuple
import contextlib
import functools
import hashlib
import hmac
from http.client import HTTPException
import io
import json
import os
from pathlib import Path
import random
import re
import shutil
import signal
import socket
import struct
import sys
import tempfile
import time
import urllib.request
import uuid
from zipfile import BadZipFile, ZipFile


Pin = namedtuple("Pin", "file sha256 url")
VELOCITY_SHA256 = "b42e65870c967e066c4ec464fcebfa115658facb676e0cce6077116b094e0b78"
PROXIES = {
    "velocity": Pin(
        "velocity-4.4.1-1.jar",
        VELOCITY_SHA256,
        f"https://fill-data.papermc.io/v1/objects/{VELOCITY_SHA256}/velocity-4.4.1-1.jar",
    ),
    "bungee": Pin(
        "bungeecord-2122.jar",
        "a66fafc43f0b0b4da7a81ea2450363e61d64cd9c9fe590000faee5f53bdf9138",
        "https://github.com/SpigotMC/BungeeCord/releases/download/build/b2122/BungeeCord.jar",
    ),
}

# The protocol number of each Minecraft version, and the ids of the packets a client is sent.
Packets = namedtuple("Packets", "protocol plugin join start_config chat")
MINECRAFT = {
    "26.1.2": Packets(775, plugin=0x18, join=0x31, start_config=0x76, chat=0x79),
    "26.2": Packets(776, plugin=0x18, join=0x31, start_config=0x76, chat=0x79),
    "26.3": Packets(777, plugin=0x18, join=0x32, start_config=0x78, chat=0x7C),
    "26.4.1": Packets(779, plugin=0x19, join=0x33, start_config=0x79, chat=0x7D),
}
# The ids of the packets a client sends are the same in all of them.
CLIENT_COMMAND = 0x07
CLIENT_SIGNED_COMMAND = 0x08
CLIENT_PLUGIN = 0x16
CLIENT_CONFIG_ACK = 0x10

HOST = "127.0.0.1"
SERVERS = ("lobby", "factions", "minigames")
STARTUP = 90  # seconds until a proxy listens
PATIENCE = 20  # seconds for anything else that has to happen
QUIET = 0.3  # seconds in which nothing may happen
# The proxy waits 750 ms for a server that does not answer. The rest is for a slow machine.
SILENCE = 5
RUN_LIMIT = 600  # seconds for the whole run
ANSI = re.compile(rb"\x1b\[[0-9;]*[A-Za-z]|\r")


class SmokeFailure(Exception):
    pass


def reason(error):
    return str(error) if isinstance(error, SmokeFailure) else repr(error)


def expect(actual, wanted, about=""):
    if actual != wanted:
        about = about and about + ": "
        raise SmokeFailure(f"{about}expected {brief(wanted)}, got {brief(actual)}")


def expect_in(part, text):
    if part not in text:
        raise SmokeFailure(f"expected {part!r} in {brief(text)}")


@contextlib.contextmanager
def at_most(seconds):
    began = time.monotonic()
    yield
    if (took := time.monotonic() - began) > seconds:
        raise SmokeFailure(f"took {took:.1f} s instead of at most {seconds} s")


def brief(value):
    text = repr(value)
    return text if len(text) <= 400 else text[:400] + "\u2026"


# ---- Messages between the proxy and a server -------------------------------------------------
#
# Written from the description of the format, not from the Java code, so that a mistake there does
# not cancel itself out here:
#
#   type (1 byte) | number (8) | body | signature (16)
#
# The signature is the start of HMAC-SHA256 over the direction, the session and all before it. The
# greeting uses a session of zeros and the number 0. Each side then counts up from 1.

CHANNEL = "commandprompter:net"
VERSION = 2
NO_SESSION = bytes(16)
FROM_PROXY, FROM_SERVER = b"P", b"B"
SERVER_LIMIT = 32767  # Paper disconnects the player if one message from the proxy is larger

HELLO, STATE, NO_KEY, REFUSE = 1, 2, 3, 4
LIST, LIST_RESULT, CONFIRM, CHECK, CHECK_RESULT, CONFIRM_RESULT, QUERY, QUERY_RESULT = range(16, 24)
RUN, RUN_RESULT, PROMPT, GO = 32, 33, 34, 35
ACTIONS, ACTIONS_RESULT, ACTIONS_HERE, MAY_LEAVE = 36, 37, 38, 39
FOLLOW, RUN_HERE, FOLLOW_RESULT, RAN_HERE = 48, 49, 50, 51
ASK, ASK_TARGET, ANSWER, ASK_RESULT, ASK_CANCEL = range(64, 69)
LIST_SERVERS, SERVERS_RESULT, COMPLETE, COMPLETE_RESULT = 72, 73, 74, 75
PRESETS, PRESETS_PART, PRESETS_RESULT = 80, 81, 82

OTHER_VERSION, OTHER_ID, SWITCHED_OFF = 1, 2, 3  # REFUSE
NOT_MINE, ACCEPTED, REFUSED, CANCELLED = range(4)  # RUN_RESULT and ACTIONS_RESULT
GONE, MOVE_REFUSED, CANNOT_JOIN = 1, 2, 3  # FOLLOW_RESULT
NO, YES, BUSY, NOT_THERE, TIMED_OUT = range(5)  # ANSWER and ASK_RESULT
UNANSWERED = 2  # CONFIRM_RESULT, after NO and YES


def pack(layout, *values):
    """Writes one field per letter.

    B is a byte, ? a boolean, i an int, q a long, S a text, T a list of texts, U a UUID or session,
    H a SHA-256 and R raw bytes up to the end.
    """
    out = b""
    for letter, value in zip(layout, values, strict=True):
        if letter == "S":
            # The same as Java's writeUTF for every character used here.
            text = value.encode()
            out += struct.pack(">H", len(text)) + text
        elif letter == "T":
            out += struct.pack(">H", len(value)) + b"".join(pack("S", text) for text in value)
        elif letter == "U":
            out += value.bytes
        elif letter in "HR":
            out += value
        else:
            out += struct.pack(">" + letter, value)
    return out


def unpack(layout, data):
    """Reads the fields that pack wrote. Bytes that are missing or left over are an error."""
    stream, values = io.BytesIO(data), []

    def take(size):
        if len(found := stream.read(size)) != size:
            raise SmokeFailure(f"message ends too early for {layout}: {data[:80].hex()}")
        return found

    def text():
        return take(struct.unpack(">H", take(2))[0]).decode()

    for letter in layout:
        if letter == "S":
            values.append(text())
        elif letter == "T":
            values.append([text() for _ in range(struct.unpack(">H", take(2))[0])])
        elif letter == "U":
            values.append(uuid.UUID(bytes=take(16)))
        elif letter == "H":
            values.append(take(32))
        elif letter == "R":
            values.append(stream.read())
        else:
            values.append(struct.unpack(">" + letter, take(struct.calcsize(">" + letter)))[0])
    if rest := stream.read():
        raise SmokeFailure(f"{len(rest)} bytes too many for {layout}: {data[:80].hex()}")
    return values


def unpack_rows(layout, data):
    """Reads a list with a 4-byte count at the end of a message."""
    count, data = unpack("iR", data)
    rows = []
    for _ in range(count):
        *row, data = unpack(layout + "R", data)
        rows.append(row)
    expect(data, b"", "bytes after the last row")
    return rows


def link_key(shared):
    return hmac.digest(shared.encode(), CHANNEL.encode(), "sha256")


def signature(key, direction, session, message):
    return hmac.digest(key, direction + session + message, "sha256")[:16]


def seal(key, direction, session, kind, number, body):
    message = pack("BqR", kind, number, body)
    return message + signature(key, direction, session, message)


def open_sealed(key, direction, session, frame):
    """The type, number and body of a message whose signature is right."""
    message, signed = frame[:-16], frame[-16:]
    if not hmac.compare_digest(signed, signature(key, direction, session, message)):
        raise SmokeFailure(f"message of type {frame[0]} has a wrong signature")
    return unpack("BqR", message)


@functools.lru_cache
def command_hashes(presets):
    """What both sides call the commands of a presets.json that have a run_on, by their path."""
    file, actions = json.loads(presets), {}
    for post in file.get("post_commands", ()):
        actions["post_commands/" + post["id"]] = post
    for either in file.get("conditional_post_commands", ()):
        for branch in ("if_true", "if_false"):
            actions[f"conditional_post_commands/{either['id']}/{branch}"] = either[branch]
    for gate in file.get("approval_gates", ()):
        actions[f"approval_gates/{gate['id']}/on_deny"] = gate["on_deny"]
    hashes = {}
    for path, action in actions.items():
        if "run_on" not in action:
            continue
        console = action["execute_as"] == "console"
        guarded = console and not action.get("allow_args", False)
        words = (action["run_on"], str(console).lower(), str(guarded).lower(),
                 str(action.get("delay_ticks", 0)), action["command"])
        hashes[path] = hashlib.sha256("\n".join(words).encode()).digest()
    return hashes


def pack_orders(presets, orders):
    """The run_on commands that go with a line: (path, values) or (path, values, picked name)."""
    body = pack("B", len(orders))
    for path, values, *picked in orders:
        body += pack("SH?", path, command_hashes(presets).get(path, bytes(32)), bool(picked))
        body += b"".join(id_of(name).bytes for name in picked) + pack("T", values)
    return body


def id_of(name):
    """The UUID a proxy in offline mode gives a player."""
    digest = hashlib.md5(b"OfflinePlayer:" + name.encode()).digest()
    return uuid.UUID(bytes=digest, version=3)


# ---- Minecraft packets -----------------------------------------------------------------------


def varint(number):
    out = b""
    while number >= 128:
        out += bytes([number % 128 + 128])
        number >>= 7
    return out + bytes([number])


def read_varint(stream):
    number = 0
    for shift in range(0, 35, 7):
        byte = stream.read(1)[0]
        number |= (byte & 127) << shift
        if byte < 128:
            return number
    raise SmokeFailure("a number in a packet is too long")


def string(text):
    return varint(len(text.encode())) + text.encode()


def read_string(stream):
    return stream.read(read_varint(stream)).decode()


def join_game(protocol):
    """The smallest Join Game packet both proxies accept, field by field."""
    world = string("minecraft:overworld")
    packet = struct.pack(">i", 5) + bytes([0, 1]) + world
    packet += bytes([20, 6, 6, 0, 1, 0, 0]) + world
    if protocol < 778:
        packet += bytes(8)
    packet += bytes([0, 0 if protocol >= 777 else 255])
    if protocol < 778:
        packet += bytes(1)
    packet += bytes([0, 0, 0, 63])
    if protocol >= 776:
        packet += bytes(1)
    return packet + bytes(1)


class Wire:
    """Packets over one connection. Both proxies are told not to compress them."""

    def __init__(self, reader, writer):
        self.reader, self.writer = reader, writer

    async def receive(self):
        length = 0
        for shift in range(0, 35, 7):
            byte = (await self.reader.readexactly(1))[0]
            length |= (byte & 127) << shift
            if byte < 128:
                break
        packet = io.BytesIO(await self.reader.readexactly(length))
        return read_varint(packet), packet.read()

    async def send(self, packet, body=b""):
        body = varint(packet) + body
        self.writer.write(varint(len(body)) + body)
        await self.writer.drain()


# ---- The simulated players and servers -------------------------------------------------------


class Client:
    """A player. Follows the proxy from server to server and records what it is shown."""

    def __init__(self, proxy, name):
        self.proxy, self.name = proxy, name
        self.joins, self.chat, self.leaked, self.leaving = 0, [], [], False
        self.wire = None

    async def connect(self, server, port=None):
        packets, port = self.proxy.packets, port or self.proxy.port
        self.wire = Wire(*await asyncio.open_connection(HOST, port))
        address = string(f"{server}.example.com") + struct.pack(">H", port)
        await self.wire.send(0, varint(packets.protocol) + address + varint(2))
        await self.wire.send(0, string(self.name) + uuid.uuid4().bytes)
        packet, body = await self.wire.receive()
        if packet != 2:
            raise SmokeFailure(f"{self.name} could not log in: {packet:#x} {body[:200]}")
        await self.wire.send(3)
        self.task = asyncio.create_task(self.proxy.simulate(self.play()))

    async def play(self):
        packets, playing = self.proxy.packets, False
        with contextlib.suppress(asyncio.IncompleteReadError, ConnectionError):
            while True:
                packet, body = await self.wire.receive()
                if not playing:
                    if packet == 3:
                        await self.wire.send(3)
                        playing = True
                    elif packet == 2:
                        raise SmokeFailure(f"{self.name} was disconnected: {body[:200]}")
                elif packet == packets.start_config:
                    await self.wire.send(CLIENT_CONFIG_ACK)
                    playing = False
                elif packet == packets.join:
                    self.joins += 1
                elif packet == packets.chat:
                    self.chat.append(body)
                elif packet == packets.plugin and read_string(io.BytesIO(body)) == CHANNEL:
                    self.leaked.append(body)
                self.proxy.changed.set()
        if not self.leaving:
            raise SmokeFailure(f"{self.name} lost the connection")

    async def command(self, line):
        await self.wire.send(CLIENT_COMMAND, string(line))

    async def signed_command(self, line):
        """A command with a message in it, as /msg has. Only the server checks the signature."""
        now, salt = int(time.time() * 1000).to_bytes(8, "big"), bytes(8)
        signature_of_message = string("message") + bytes(256)
        nothing_seen = varint(0) + bytes(3) + bytes(1)
        await self.wire.send(CLIENT_SIGNED_COMMAND, string(line) + now + salt + varint(1)
                             + signature_of_message + nothing_seen)

    async def reply(self):
        """Waits for the next chat message this player is shown."""
        await self.proxy.until(lambda: self.chat, f"chat message for {self.name}")
        return self.chat.pop(0)

    def leave(self):
        self.leaving = True
        if self.wire:
            self.wire.writer.close()


Page = namedtuple("Page", "rows total silent")
Listed = namedtuple("Listed", "name server skin label")
Question = namedtuple("Question", "id asker server text millis")


class Seat:
    """One player's connection to one simulated server, which speaks for that player there."""

    def __init__(self, proxy, server, player, wire, visit):
        self.proxy, self.server, self.player, self.wire = proxy, server, player, wire
        self.visit = visit  # how many servers this player has been on
        self.channel_known = False
        self.muted = False  # whether the client keeps what the server says from getting through
        self.greeting = self.session = None
        self.linked, self.sent, self.requests = False, 0, 0
        self.typed, self.inbox = [], []

    def __str__(self):
        return f"{self.player} on {self.server.name}"

    async def send(self, kind, body=b""):
        await self.raw(self.sign(kind, body))

    def sign(self, kind, body, key=None, direction=FROM_SERVER, session=None):
        self.sent += 1
        return seal(
            key or self.proxy.key, direction, session or self.session, kind, self.sent, body)

    async def raw(self, frame):
        if self.proxy.seats.get(self.player) not in (self, None):
            raise SmokeFailure(f"{self} has moved to another server")
        if not self.muted:
            await self.wire.send(self.proxy.packets.plugin, string(CHANNEL) + frame)

    async def next(self, kind, starts=b""):
        """Waits for a message of this type and returns what follows starts in its body."""
        def arrived():
            for message in self.inbox:
                if message[0] == kind and message[1].startswith(starts):
                    self.inbox.remove(message)
                    return message
            return None

        message = await self.proxy.until(arrived, f"message of type {kind} for {self}")
        return message[1][len(starts):]

    async def request(self, kind, layout="", *values):
        """Asks the proxy something and returns the number that its answer will carry."""
        self.requests += 1
        await self.send(kind, pack("q" + layout, self.requests, *values))
        return self.requests

    async def answer(self, kind, request):
        return await self.next(kind, pack("q", request))

    async def outcome(self, kind, request):
        """The code and the reason that end a command, a move or an approval."""
        return tuple(unpack("BS", await self.answer(kind, request)))

    async def expect_typed(self, line):
        await self.proxy.until(lambda: self.typed, f"typed command for {self}")
        expect(self.typed.pop(0), line, f"command typed by {self}")

    async def expect_prompt(self, line):
        expect(unpack("S", await self.next(PROMPT)), [line], "line handed to the prompts")

    async def sync(self):
        """Returns once the proxy has handled all that this seat has sent.

        The proxy reads one connection in order and answers this without asking anyone.
        """
        await self.page(limit=0)

    async def quiet(self):
        """Nothing may arrive here for a moment."""
        await asyncio.sleep(QUIET)
        if self.linked:
            await self.sync()
        expect((self.typed, self.inbox), ([], []), f"what reached {self}")

    # One method for each question the plugin asks.

    async def page(self, text="", offset=0, limit=45, where=(), who="", others=True, fresh=False):
        """A page of players, or the name of the server that does not exist."""
        request = await self.request(
            LIST, "Sii??TS", text, offset, limit, others, fresh, where, who)
        unknown, rest = unpack("BR", await self.answer(LIST_RESULT, request))
        if unknown:
            return unpack("S", rest)[0]
        total, silent, rest = unpack("iTR", rest)
        rows = unpack_rows("USSSS", rest)
        for player, name, *_ in rows:
            expect(player, id_of(name), f"UUID of {name}")
        return Page([Listed(*row) for _, *row in rows], total, silent)

    async def names(self, **query):
        return [row.name for row in (await self.page(**query)).rows]

    async def confirm(self, target, who="", where=()):
        """Where the picked player is, None when the click does not stand, or UNANSWERED."""
        return await self.confirmed(await self.request(CONFIRM, "STS", target, where, who))

    async def confirmed(self, request):
        answer, rest = unpack("BR", await self.answer(CONFIRM_RESULT, request))
        if answer != YES:
            expect(rest, b"", "rest of a refused click")
            return None if answer == NO else answer
        player, name, server = unpack("USS", rest)
        expect(player, id_of(name), f"UUID of {name}")
        return name, server

    async def run(self, line, *orders, presets=None):
        """Finishes a command and has the proxy run it, if the proxy accepts it."""
        run, outcome = await self.finish(line, *orders, presets=presets)
        if outcome[0] != ACCEPTED:
            return outcome
        outcome = await self.go(run)
        if outcome[0] == ACCEPTED:
            await self.may_leave(run)
        return outcome

    async def finish(self, line, *orders, presets=None):
        """The number of a finished command, and what the proxy will do with it if told to go."""
        orders = pack_orders(presets or self.proxy.presets, orders)
        run = await self.request(RUN, "SR", line, orders)
        return run, await self.outcome(RUN_RESULT, run)

    async def go(self, run):
        """Whether the proxy runs a command that it accepted."""
        return await self.outcome(RUN_RESULT, await self.request(GO, "q", run))

    async def may_leave(self, run):
        """This server has done everything that belongs to the command."""
        await self.send(MAY_LEAVE, pack("q", run))

    async def connect(self, server):
        """Sends the player there through BungeeCord's own channel. Velocity knows it too."""
        words = (struct.pack(">H", len(word)) + word.encode() for word in ("Connect", server))
        await self.wire.send(
            self.proxy.packets.plugin, string("bungeecord:main") + b"".join(words))

    async def act(self, *orders, presets=None):
        orders = pack_orders(presets or self.proxy.presets, orders)
        return await self.outcome(ACTIONS_RESULT, await self.request(ACTIONS, "R", orders))

    async def follow(self, target, line, *orders):
        orders = pack_orders(self.proxy.presets, orders)
        return await self.request(FOLLOW, "US?R", id_of(target), line, False, orders)

    async def ask(self, target, seconds=30, just_left=False):
        return await self.request(ASK, "SSi?", target, "Trade?", seconds * 1000, just_left)

    async def asked(self):
        """The question that is shown to the player here."""
        ident, player, *shown = unpack("qUSSSi", await self.next(ASK_TARGET))
        expect(player, id_of(shown[0]), "UUID of the player who asks")
        return Question(ident, *shown)

    async def decide(self, question, decision):
        await self.send(ANSWER, pack("qB", question.id, decision))

    async def expect_withdrawn(self, question):
        expect(unpack("q", await self.next(ASK_CANCEL)), [question.id], "withdrawn question")

    async def servers(self, offset=0, limit=45):
        """Title, icon, whether it is up, and number of players, by server name."""
        request = await self.request(LIST_SERVERS, "ii", offset, limit)
        total, rest = unpack("iR", await self.answer(SERVERS_RESULT, request))
        return {name: tuple(row) for name, *row in unpack_rows("SSS?i", rest)}, total

    async def complete(self, line):
        request = await self.request(COMPLETE, "S", line)
        return unpack("T", await self.answer(COMPLETE_RESULT, request))[0]

    async def shared_presets(self):
        await self.send(PRESETS)
        file, index, parts = b"", 0, 1
        while index < parts:
            part, parts, found = unpack("iiR", await self.next(PRESETS_PART))
            expect(part, index, "part of presets.json")
            file, index = file + found, index + 1
        return file

    async def uses_presets(self, problem=""):
        """Says that this server can use the presets it was offered, or why it cannot."""
        await self.send(PRESETS_RESULT, pack("HS", self.presets, problem))


class Server:
    """A Paper server that has the plugin unless a case says otherwise."""

    def __init__(self, proxy, name):
        self.proxy, self.name = proxy, name
        self.plugin = True
        self.knows_key = True
        self.refuses = None  # the reason it gives for not linking
        self.reports = True  # answers a greeting at once
        self.answers = True  # answers the proxy's questions about its players at once
        self.pings = True  # replies to a ping
        self.kicks = False  # turns away everyone who connects now, as a whitelist does
        self.decides = None  # an event that it waits for before it does that
        self.hidden, self.labels, self.tags = set(), {}, ("<", ">")
        self.who = {}  # the names that pass a filter here, by filter
        self.asked = []  # the proxy's questions: (type, viewer, filter)
        self.logins = 0  # how many have begun here
        self.largest = 0  # size of the largest message from the proxy

    async def start(self):
        self.listener = await asyncio.start_server(self.accept, HOST, 0)
        return self.listener.sockets[0].getsockname()[1]

    def stop_listening(self):
        """Goes down for anyone who is not connected yet."""
        self.listener.close()

    async def accept(self, reader, writer):
        # A player who goes to another server ends the connection here.
        with contextlib.suppress(asyncio.IncompleteReadError, ConnectionError):
            await self.proxy.simulate(self.serve(Wire(reader, writer)))
        writer.close()

    async def serve(self, wire):
        kicks = self.kicks
        handshake = io.BytesIO((await wire.receive())[1])
        read_varint(handshake), read_string(handshake), handshake.read(2)
        if read_varint(handshake) == 1:
            await self.ping(wire)
            return
        seat = await self.login(wire, kicks)
        try:
            while True:
                packet, body = await wire.receive()
                if packet in (CLIENT_COMMAND, CLIENT_SIGNED_COMMAND):
                    seat.typed.append(read_string(io.BytesIO(body)))
                elif packet == CLIENT_PLUGIN:
                    stream = io.BytesIO(body)
                    channel, data = read_string(stream), stream.read()
                    if channel == "minecraft:register" and CHANNEL.encode() in data:
                        seat.channel_known = True
                    if channel == CHANNEL and self.plugin:
                        await self.message(seat, data)
                self.proxy.changed.set()
        finally:
            if self.proxy.seats.get(seat.player) is seat:
                del self.proxy.seats[seat.player]
                self.proxy.changed.set()

    async def ping(self, wire):
        if not self.pings:
            await wire.reader.read()  # until the proxy gives up
            return
        await wire.receive()
        await wire.send(0, string(json.dumps({
            "version": {"name": "test", "protocol": self.proxy.packets.protocol},
            "players": {"max": 1, "online": 0},
            "description": {"text": ""},
        })))
        await wire.send(1, (await wire.receive())[1])

    async def login(self, wire, kicks):
        protocol = self.proxy.packets.protocol
        start = io.BytesIO((await wire.receive())[1])
        player, ident = read_string(start), start.read(16)
        self.logins += 1
        self.proxy.changed.set()
        if kicks:
            if self.decides:
                await self.decides.wait()
            await wire.send(0, string(json.dumps({"text": "not on the whitelist"})))
            raise ConnectionError  # the server ends the connection, as BungeeCord expects
        if self.proxy.modern:
            await wire.send(4, varint(1) + string("velocity:player_info") + bytes([1]))
            await wire.receive()
        success = ident + string(player) + varint(0)
        if protocol >= 776:
            success += uuid.uuid4().bytes
        if protocol >= 778:
            success += bytes(1)
        await wire.send(2, success)
        await wire.receive()
        await wire.send(3)
        seat = self.proxy.take_seat(self, player, wire)
        while True:
            packet, body = await wire.receive()
            if packet == 2 and CHANNEL.encode() in body:
                seat.channel_known = True
            if packet == 3:
                break
        await wire.send(self.proxy.packets.join, join_game(protocol))
        self.proxy.seats[player] = seat
        self.proxy.changed.set()
        return seat

    async def message(self, seat, frame):
        """What the plugin does with a message from the proxy."""
        self.largest = max(self.largest, len(frame))
        if frame[0] == HELLO:
            await self.greeted(seat, frame)
            return
        kind, _, body = open_sealed(self.proxy.key, FROM_PROXY, seat.session, frame)
        if kind in (CHECK, QUERY) and self.answers:
            await self.vouch(seat, kind, body)
        else:
            seat.inbox.append((kind, body))

    async def greeted(self, seat, frame):
        """Answers a greeting. After a reload of the server, it answers the last one again."""
        seat.greeting, seat.linked = frame, False
        if not seat.channel_known:
            raise SmokeFailure("greeted before Paper knows the channel, so it could not answer")
        if not self.knows_key:
            await seat.raw(bytes([NO_KEY]))
            return
        _, number, body = open_sealed(self.proxy.key, FROM_PROXY, NO_SESSION, frame)
        version, session, server, player, seat.presets, seat.menus = unpack("BUSUHT", body)
        expect((number, version, server, player), (0, VERSION, self.name, id_of(seat.player)),
               "number, version, server and player in the greeting")
        if session.bytes != seat.session:
            seat.session, seat.sent = session.bytes, 0
        if self.refuses:
            await seat.send(REFUSE, pack("BB", VERSION, self.refuses))
        elif self.reports:
            await self.report(seat)

    async def report(self, seat):
        name = seat.player
        label = self.labels.get(name, "label of " + name)
        seat.linked = True
        await seat.send(STATE, pack(
            "?SSSS", name not in self.hidden, skin_of(name), label, *self.tags))

    async def report_again(self, seat):
        """Reports a change and returns once the proxy knows it."""
        await self.report(seat)
        await seat.sync()

    async def vouch(self, seat, kind, body):
        question, *picked, viewer, name, who = unpack(
            "qUUSS" if kind == CHECK else "qUSS", body)
        expect(viewer, id_of(name), "UUID of the viewer")
        self.asked.append((kind, name, who))
        passing = self.who.get(who, ())
        if kind == CHECK:
            passes = any(
                at.server is self and [id_of(player)] == picked and player not in self.hidden
                and (not who or player in passing)
                for player, at in self.proxy.seats.items())
            await seat.send(CHECK_RESULT, pack("q?", question, passes))
        else:
            ids = b"".join(id_of(name).bytes for name in passing)
            await seat.send(QUERY_RESULT, pack("q?iR", question, True, len(passing), ids))


def skin_of(name):
    return hashlib.sha256(name.encode()).hexdigest()


# ---- The proxy under test --------------------------------------------------------------------


def velocity_files(port, ports, setup):
    servers = "".join(f'{name} = "{HOST}:{number}"\n' for name, number in ports.items())
    # Who joins a server by its name still goes to the lobby when that server dies.
    hosts = "".join(f'"{name}.example.com" = ["{name}", "lobby"]\n' for name in ports)
    # Without a command-rate-limit of 0, Velocity passes a command that follows another one within
    # 50 ms straight on to the server. The simulated sides send no keep-alive, so neither proxy may
    # drop a connection because it is silent.
    return {
        "velocity.toml": f"""config-version = "2.9"
bind = "{HOST}:{port}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "{setup.forwarding}"
forwarding-secret-file = "forwarding.secret"
[servers]
{servers}try = ["lobby"]
[forced-hosts]
{hosts}[advanced]
compression-threshold = -1
login-ratelimit = 0
command-rate-limit = 0
read-timeout = {RUN_LIMIT * 1000}
""",
        "plugins/bStats/config.txt": "enabled=false\n",
    }


def bungee_files(port, ports, setup):
    hosts = "".join(f"    {name}.example.com: {name}\n" for name in ports)
    servers = "".join(
        f"  {name}:\n    address: {HOST}:{number}\n"
        f"    restricted: {str(name in setup.restricted).lower()}\n"
        for name, number in ports.items())
    return {
        "config.yml": f"""online_mode: false
enforce_secure_profile: false
connection_throttle: -1
timeout: {RUN_LIMIT * 1000}
network_compression_threshold: -1
ip_forward: true
listeners:
- host: {HOST}:{port}
  force_default_server: false
  priorities: [lobby]
  query_enabled: false
  forced_hosts:
{hosts}servers:
{servers}{setup.bungee_rights}""",
        "plugins/bStats/config.yml": "enabled: false\n",
    }


TAKEN_PORTS, GENERATED_KEYS = set(), set()


def free_port():
    """A port outside the ranges from which Linux and macOS pick one for any other connection."""
    while True:
        port = random.randrange(20000, 32000)
        with contextlib.suppress(OSError), socket.socket() as probe:
            probe.bind((HOST, port))
            if port not in TAKEN_PORTS:
                TAKEN_PORTS.add(port)
                return port


class Console:
    """A program that this script started, with what it prints and what can be typed into it.

    Whoever inherits from this has until() and simulate(), and the event changed.
    """

    process, output, stopping = None, b"", False

    def text(self, start=0):
        return ANSI.sub(b"", self.output[start:]).decode(errors="replace")

    async def console(self, line, ready):
        """Types a line and returns what is printed up to ready."""
        start = len(self.output)
        self.process.stdin.write(line.encode() + b"\n")
        return await self.until(
            lambda: ready(text := self.text(start)) and text, f"expected reply to {line!r}")

    async def launch(self, java, options, root, log, **variables):
        """Starts a Java program in this directory, with these variables in its environment."""
        # Whoever is killed leaves behind the libraries that it has unpacked.
        temp = root / "tmp"
        temp.mkdir(exist_ok=True)
        self.process = await asyncio.create_subprocess_exec(
            java, f"-Djava.io.tmpdir={temp}", *options, cwd=root, env=os.environ | variables,
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT, start_new_session=True)
        self.reading = asyncio.create_task(self.simulate(self.read_console(log)))

    async def read_console(self, log):
        with log.open("ab") as file:
            while chunk := await self.process.stdout.read(65536):
                file.write(chunk)
                file.flush()
                self.output += chunk
                self.changed.set()
        code = await self.process.wait()
        if not self.stopping:
            raise SmokeFailure(f"{self} exited with {code}")

    async def kill(self):
        """Ends exactly the process that launch() started."""
        if self.process:
            self.stopping = True
            with contextlib.suppress(ProcessLookupError):
                self.process.kill()
            await self.process.wait()
            await self.reading


class Proxy(Console):
    """A running proxy, the servers behind it and the players on it."""

    def __init__(self, kind, version, setup):
        self.kind, self.packets, self.setup = kind, MINECRAFT[version], setup
        self.modern = kind == "velocity" and setup.forwarding == "modern"
        self.presets, self.forwarding_secret = setup.presets, str(uuid.uuid4())
        self.servers = {name: Server(self, name) for name in SERVERS}
        self.clients, self.seats, self.visits = {}, {}, {}
        self.changed, self.fault, self.passed = asyncio.Event(), None, []
        self.greets = True  # not after a start with a broken file, until a reload

    def __str__(self):
        return "the proxy"

    # What a case uses.

    @contextlib.contextmanager
    def check(self, name):
        """One thing the proxy has to get right. The name says what, for whoever sees it fail."""
        if name in self.passed:
            raise SmokeFailure(f'there are two checks named "{name}"')
        try:
            yield
            if self.fault:
                raise self.fault
        except Exception as error:
            # What broke first says more than what broke because of it, such as a lost connection.
            raise SmokeFailure(f'check "{name}": {reason(self.fault or error)}') from error
        self.passed.append(name)

    async def until(self, ready, what, patience=PATIENCE):
        """Waits until ready() gives something, and returns that. Fails early if a side broke."""
        try:
            async with asyncio.timeout(patience):
                while True:
                    if self.fault:
                        raise self.fault
                    if found := ready():
                        return found
                    self.changed.clear()
                    await self.changed.wait()
        except TimeoutError:
            raise SmokeFailure(f"no {what} within {patience} s") from None

    async def eventually(self, ask, wanted):
        """Asks again until the answer is right, for a change that the proxy makes by itself."""
        limit = time.monotonic() + PATIENCE
        while (found := await ask()) != wanted:
            if time.monotonic() > limit:
                expect(found, wanted, f"after {PATIENCE} s")
            await asyncio.sleep(0.1)

    async def join(self, player, server):
        client = self.clients[player] = Client(self, player)
        self.visits.pop(player, None)
        await client.connect(server)
        return client, await self.at(player, server)

    async def at(self, player, server):
        """Waits until the player is in game on that server and the proxy has heard from it."""
        where, client = self.servers[server], self.clients[player]

        def there():
            seat = self.seats.get(player)
            arrived = seat and seat.server is where and client.joins == seat.visit
            greets = self.greets and where.plugin and where.knows_key
            return seat if arrived and (seat.session or not greets) else None

        seat = await self.until(there, f"arrival of {player} on {server}")
        if seat.linked:
            await seat.sync()
        return seat

    async def expect_status(self, **wanted):
        """Waits until /cmdpproxy status shows these servers like this. Values are patterns."""
        line = re.compile(rf"\b({'|'.join(SERVERS)}): (.+)\n")
        limit = time.monotonic() + PATIENCE
        while True:
            text = await self.console(
                "cmdpproxy status", lambda t: len(line.findall(t)) == len(SERVERS))
            found = dict(line.findall(text))
            if all(re.fullmatch(wanted[name], found[name]) for name in wanted):
                return
            if time.monotonic() > limit:
                raise SmokeFailure(f"status: expected {wanted}, got {found}")
            await asyncio.sleep(0.1)

    async def reload(self, config=None, presets=None):
        """Reloads the proxy part and waits until every server has been greeted again."""
        self.write(config, presets)
        self.presets, self.greets = presets or self.presets, True
        before = {seat: seat.session for seat in self.seats.values()
                  if seat.server.plugin and seat.server.knows_key}
        await self.console("cmdpproxy reload", lambda t: "Reloaded" in t)

        def left(seat):  # the proxy may forget a player before it ends their connection here
            return self.seats.get(seat.player) is not seat

        await self.until(lambda: all(s.session != old or left(s) for s, old in before.items()),
                         "new greeting after a reload")
        for seat in before:
            if seat.linked and not left(seat):
                await seat.sync()

    async def expect_reload_refused(self, *reasons, config=None, presets=None):
        self.write(config, presets)
        text = await self.console(
            "cmdpproxy reload", lambda t: re.search("(Nothing changed|Reloaded).*\n", t))
        for reason in ("Nothing changed", *reasons):
            expect_in(reason, text)

    # What the simulated sides use.

    async def simulate(self, side):
        """Runs a simulated side. What goes wrong there fails the check that is running."""
        try:
            await side
        except (asyncio.IncompleteReadError, ConnectionError):
            raise
        except Exception as error:
            self.fault = self.fault or error
            self.changed.set()

    def take_seat(self, server, player, wire):
        self.visits[player] = self.visits.get(player, 0) + 1
        return Seat(self, server, player, wire, self.visits[player])

    # Starting and stopping.

    def own_files(self):
        """The settings of the proxy itself, by the name of the file."""
        files = velocity_files if self.kind == "velocity" else bungee_files
        return files(self.port, self.ports, self.setup)

    async def add_server(self, name, warning):
        """The owner adds a server while the proxy runs, and is warned. Returns what it prints."""
        self.servers[name] = Server(self, name)
        self.ports[name] = await self.servers[name].start()
        for file, text in self.own_files().items():
            (self.root / file).write_text(text)
        command = "velocity reload" if self.kind == "velocity" else "greload"
        return await self.console(command, lambda t: "reloaded" in t and warning in t)

    def write(self, config, presets):
        if config is not None:
            (self.data / "config.yml").write_text(config)
        if presets is not None:
            (self.data / "presets.json").write_bytes(presets)

    async def start(self, java, jar, plugin, root, log, probe=None):
        self.port, self.root = free_port(), root
        self.ports = {name: await server.start() for name, server in self.servers.items()}
        velocity, variables, files = self.kind == "velocity", {}, self.own_files()
        self.data = root / "plugins" / ("commandprompter" if velocity else "CommandPrompter")
        self.data.mkdir(parents=True)
        shutil.copyfile(plugin, root / "plugins/CommandPrompter.jar")
        if velocity:
            files["forwarding.secret"] = self.forwarding_secret
            if self.setup.secret_in_environment:  # where Velocity looks first
                files["forwarding.secret"] = "another secret"
                variables["VELOCITY_FORWARDING_SECRET"] = self.forwarding_secret
            if self.setup.velocity_rights:
                shutil.copyfile(probe, root / "plugins/PermissionProbe.jar")
                files["plugins/permissionprobe/permissions.properties"] = (
                    self.setup.velocity_rights + self.setup.others)
        elif self.setup.others:
            shutil.copyfile(probe, root / "plugins/PermissionProbe.jar")
            files["plugins/ServerProbe/others.properties"] = self.setup.others
        for name, text in files.items():
            (root / name).parent.mkdir(exist_ok=True)
            (root / name).write_text(text)
        self.write(self.setup.config, self.presets)
        if self.setup.key:
            (self.data / "network.key").write_text(self.setup.key + "\n")
        # Compiling with C1 only halves the processor time of a proxy that lives for seconds.
        await self.launch(java, (
            "-Xmx256M", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1",
            "-Dterminal.jline=false", "-Dterminal.ansi=false", "-jar", str(jar)),
            root, log, **variables)
        await self.until(lambda: f"Listening on /{HOST}:" in self.text(), "open port", STARTUP)
        self.key = link_key(self.shared_secret())

    def shared_secret(self):
        """What the owner has to share with the servers, if anything."""
        file = self.data / "network.key"
        if self.modern and not self.setup.key:
            if file.exists():
                raise SmokeFailure("wrote network.key although the forwarding secret is enough")
            return self.forwarding_secret
        if not self.setup.key:
            expect_in("network.key to plugins/CommandPrompterPaper/", self.text())
            if file.read_text() in GENERATED_KEYS:
                raise SmokeFailure("generated the same network.key as another proxy")
            GENERATED_KEYS.add(file.read_text())
        elif self.modern:
            expect_in("network.key instead of the forwarding secret", self.text())
        return file.read_text().strip()

    async def stop(self):
        """Ends exactly the process that start() launched, and all connections."""
        for client in self.clients.values():
            client.leave()
        for server in self.servers.values():
            if hasattr(server, "listener"):
                server.listener.close()
        # Nothing it would save is kept, and BungeeCord takes three seconds to shut down.
        await self.kill()


# ---- The cases -------------------------------------------------------------------------------
#
# A case is a list of parts that run one after the other on the same proxy. Alice is the one who
# uses menus and commands. @checks says how many checks a part makes, so that one that is skipped by
# accident fails the run.


def checks(count, bungee=0):
    """The number of checks in a part, and how many more there are on BungeeCord."""
    def mark(part):
        part.checks = {"velocity": count, "bungee": count + bungee}
        return part
    return mark


def expect_refused(outcome, reason=""):
    expect(outcome[0], REFUSED, f"outcome with the reason {outcome[1]!r}")
    if not outcome[1]:
        raise SmokeFailure("refused without a reason")
    expect_in(reason, outcome[1])


@checks(7)
async def pickers(proxy):
    """The player picker and the server picker."""
    alice, lobby = await proxy.join("Alice", "lobby")
    with proxy.check("a server that accepts a ping but never replies counts as down"):
        proxy.servers["factions"].pings = False
        with at_most(SILENCE):
            await lobby.servers()

        async def up():
            return {name: up for name, (_, _, up, _) in (await lobby.servers())[0].items()}

        # On a small machine, the first ping of a proxy can take longer than the proxy waits.
        await proxy.eventually(up, {"lobby": True, "factions": False, "minigames": True})
    await proxy.join("Bob", "factions")
    await proxy.join("Cleo", "minigames")

    with proxy.check("lists players on other servers"):
        expect(await lobby.page(), Page([
            Listed("Bob", "factions", skin_of("Bob"), "label of Bob"),
            Listed("Cleo", "minigames", skin_of("Cleo"), "label of Cleo"),
        ], 2, []))
    with proxy.check("lists the viewer unless left out"):
        expect(await lobby.names(others=False), ["Alice", "Bob", "Cleo"])
    with proxy.check("search matches player and server names"):
        expect(await lobby.names(text="factions"), ["Bob"])
        expect(await lobby.names(text="CLE"), ["Cleo"])
    with proxy.check("splits the list into pages"):
        page = await lobby.page(offset=1, limit=1)
        expect(([row.name for row in page.rows], page.total), (["Cleo"], 2))
    with proxy.check("lists servers with player counts"):
        everything = {name: (name, "", True, 1) for name in SERVERS}
        expect(await lobby.servers(), (everything, 3))
        expect(await lobby.servers(offset=1, limit=1), ({"lobby": everything["lobby"]}, 3))
    with proxy.check("marks a server that is down"):
        await alice.command("server factions")
        factions = await proxy.at("Alice", "factions")
        proxy.servers["lobby"].stop_listening()
        expect((await factions.servers())[0]["lobby"], ("lobby", "", False, 0))


@checks(3)
async def clicks(proxy):
    """A click is checked on the picked player's own server. Vanished players look offline."""
    alice, minigames = proxy.seats["Alice"], proxy.servers["minigames"]
    bob, cleo = proxy.seats["Bob"], proxy.seats["Cleo"]

    with proxy.check("a click and a typed name are checked on that player's server"):
        expect(await alice.confirm(str(id_of("Bob"))), ("Bob", "factions"))
        expect(await alice.confirm("cleo"), ("Cleo", "minigames"))
        expect(minigames.asked, [(CHECK, "Alice", "")])
    with proxy.check("only the connection that was asked can answer the check"):
        minigames.answers = False
        request = await alice.request(CONFIRM, "STS", "Cleo", [], "")
        question = unpack("qR", await cleo.next(CHECK))[0]
        await bob.send(CHECK_RESULT, pack("q?", question, True))
        await bob.sync()
        await cleo.send(CHECK_RESULT, pack("q?", question, False))
        expect(await alice.confirmed(request), None)
        minigames.answers = True
    with proxy.check("a vanished player is not listed, counted, picked or followed"):
        minigames.hidden.add("Cleo")
        await minigames.report_again(cleo)
        page = await alice.page()
        expect(([row.name for row in page.rows], page.total), (["Bob"], 1))
        expect((await alice.servers())[0]["minigames"][3], 0, "players on minigames")
        expect(await alice.confirm("Cleo"), None)
        request = await alice.follow("Cleo", "server lobby")
        expect((await alice.outcome(FOLLOW_RESULT, request))[0], GONE)
        minigames.hidden.clear()
        await minigames.report_again(cleo)


@checks(10)
async def commands(proxy):
    """Prompts in proxy commands, and what a server may finish for a player."""
    alice, factions = proxy.clients["Alice"], proxy.servers["factions"]
    here = proxy.seats["Alice"]
    # Velocity's /server takes one word, and only letters that the name of a server can have.
    wrong = (ACCEPTED if proxy.kind == "bungee" else CANCELLED, "")

    async def prompted(line):
        await alice.command(line)
        await here.expect_prompt(line)

    with proxy.check("refuses a proxy command that the player did not type"):
        expect(here.menus, [], "menu-commands")
        expect_refused(await here.run("server minigames"), "menu-commands")
        request = await here.follow("Cleo", "tpa Cleo")
        code, reason = await here.outcome(FOLLOW_RESULT, request)
        expect(code, MOVE_REFUSED)
        expect_in("menu-commands", reason)
    with proxy.check("a finished server command stays on the server"):
        expect(await here.run("warp spawn"), (NOT_MINE, ""))
    with proxy.check("a prompt in a proxy command reaches the server and can be finished"):
        await prompted("server <Where to?>")
        expect(await here.run("server nowhere"), (ACCEPTED, ""))
        await alice.reply()
    with proxy.check("a finished command runs only once the server says go"):
        alice.chat.clear()
        await prompted("server <Where to?>")
        run, outcome = await here.finish("server nowhere")
        expect(outcome, (ACCEPTED, ""))
        expect_refused(await here.go(run + 1), "does not wait")
        await here.quiet()
        expect(alice.chat, [], "chat messages before the command may run")
        expect(await here.go(run), (ACCEPTED, ""))
        await alice.reply()
        expect_refused(await here.go(run), "does not wait")
    with proxy.check("a line that is handed back runs once, without a loop"):
        alice.chat.clear()
        await prompted("server <red>Hi")
        expect(await here.run("server <red>Hi"), wrong)
        await alice.reply()
        await here.quiet()
        expect(alice.chat, [], "more chat messages")
    with proxy.check("a prompt in a signed command does not disconnect the player"):
        line = "server nowhere <When?>"
        await alice.signed_command(line)
        # Velocity has to pass a signed command on, so it reaches the server as it was typed.
        await (here.expect_typed if proxy.kind == "velocity" else here.expect_prompt)(line)
        expect(await here.run("server nowhere now"), wrong)
        await alice.reply()
    with proxy.check("leaves server commands alone"):
        await alice.command("warp <Where to?>")
        await here.expect_typed("warp <Where to?>")
        await here.quiet()
    with proxy.check("only the tags of a typed command may change, and only once"):
        await prompted("server <Where to?> <When?> now")
        for line in ("server nowhere", "server now nowhere", "server"):
            expect_refused(await here.run(line), "did not type")
        expect(await here.run("server nowhere at once now"), wrong)
        await alice.reply()
        expect_refused(await here.run("server nowhere at once now"))
    with proxy.check("a server cannot declare that commands without a tag have one"):
        factions.tags = "[[", "]]"
        await factions.report_again(here)
        await prompted(r"server [[Where to?]] a\[[b")
        expect(await here.run("server nowhere a[[b"), wrong)
        await alice.reply()
        for tags, line in ((("", ""), "server nowhere"), (("no", "e"), "server nowhere"),
                           (("n", "#"), "server nowhere #"), (("#", "e"), "server # nowhere"),
                           (("_", "_"), "server some_where to_go"),
                           ((":", "="), "server a:b lobby=no"),
                           (("#", " "), "server # nowhere")):
            factions.tags = tags
            await factions.report_again(here)
            await alice.command(line)
            await alice.reply()
            expect_refused(await here.run("server minigames"))
            expect(here.inbox, [], f"messages with the tags {tags}")
        await proxy.expect_status(factions="linked, no prompts in proxy commands.*")
        factions.tags = "<", ">"
        await factions.report_again(here)
        await proxy.expect_status(factions="linked")
    with proxy.check("completes proxy commands"):
        expect_in("minigames", await here.complete("server min"))


@checks(3)
async def messages(proxy):
    """What the link itself guarantees."""
    alice, here = proxy.clients["Alice"], proxy.seats["Alice"]
    bob = proxy.seats["Bob"]

    with proxy.check("shares a presets.json of full size in parts that Paper accepts"):
        expect(here.presets, hashlib.sha256(proxy.presets).digest(), "hash in the greeting")
        if await here.shared_presets() != proxy.presets:
            raise SmokeFailure("presets.json arrived changed")
        if here.server.largest > SERVER_LIMIT:
            raise SmokeFailure(f"sent a message of {here.server.largest} bytes")
    with proxy.check("a message from a client never reaches the server"):
        await alice.wire.send(CLIENT_PLUGIN, string(CHANNEL) + bytes([PROMPT]) + bytes(60))
        await here.quiet()
    with proxy.check("drops forged, reflected, foreign and repeated messages"):
        question = pack("qii", 1000, 0, 45)
        for frame in (
                here.sign(LIST_SERVERS, question, key=bytes(32)),
                here.sign(LIST_SERVERS, question, direction=FROM_PROXY),
                here.sign(LIST_SERVERS, question, session=bob.session)):
            await here.raw(frame)
            await here.quiet()
        frame = here.sign(LIST_SERVERS, question)
        await here.raw(frame)
        await here.answer(SERVERS_RESULT, 1000)
        await here.raw(frame)
        await here.quiet()


@checks(10)
async def leaving(proxy):
    """A player stays on a server while it still has to do something for their command."""
    zoe, here = await proxy.join("Zoe", "lobby")
    _, there = await proxy.join("Yara", "minigames")
    lobby, factions, minigames = proxy.servers.values()

    async def chooses(seat, server):
        """The player finishes a command that takes them there."""
        await proxy.clients[seat.player].command("server <Where to?>")
        await seat.expect_prompt("server <Where to?>")
        run, outcome = await seat.finish(f"server {server}")
        expect(outcome, (ACCEPTED, ""))
        expect(await seat.go(run), (ACCEPTED, ""))
        return run

    async def goes(seat, server):
        """The same, but their server does not say that they may leave."""
        run = await chooses(seat, server)
        await seat.quiet()  # the command runs only now
        return run

    with proxy.check("a player stays until their server says that they may leave"):
        run = await goes(here, "factions")
        await proxy.reload()
        await here.quiet()
        await here.may_leave(run)
        with at_most(3):
            here = await proxy.at("Zoe", "factions")
    with proxy.check("a server keeps a player for five seconds at most, whatever it starts"):
        # It sends them where nobody gets in and to where they are, so they would stay. But every
        # second, they choose another server.
        lobby.kicks, choices, began = True, 0, time.monotonic()
        with at_most(9), contextlib.suppress(ConnectionError):
            while proxy.seats.get("Zoe") is here and time.monotonic() - began <= 9:
                nothing = pack_orders(proxy.presets, ())
                run = await here.request(RUN, "SR", "server lobby", nothing)
                await here.request(GO, "q", run)
                await here.connect("factions")
                await asyncio.sleep(0.03)
                if time.monotonic() - began > choices + 0.5:
                    choices += 1
                    await zoe.command("server minigames")
        here = await proxy.at("Zoe", "minigames")
        if (took := time.monotonic() - began) < 4.5:
            raise SmokeFailure(f"left after {took:.1f} s instead of 5 s")
        await here.quiet()
        lobby.kicks = False
    with proxy.check("a player who chooses another server meanwhile goes only there"):
        logins, zoe.chat = factions.logins, []
        run = await goes(here, "factions")
        await zoe.command("server lobby")
        await asyncio.sleep(1)  # nothing says when it has run
        await here.may_leave(run)
        with at_most(3):
            here = await proxy.at("Zoe", "lobby")
        expect((factions.logins, zoe.chat), (logins, []), "logins on factions, chat messages")
    # In the next four, players do not go to factions after all.
    with proxy.check("nobody stays on a server that is gone"):
        await goes(there, "factions")
        there.wire.writer.close()
        with at_most(3):
            there = await proxy.at("Yara", "lobby")
    with proxy.check("whoever quits meanwhile does not arrive"):
        xena, seat = await proxy.join("Xena", "lobby")
        await goes(seat, "factions")
        xena.leave()
        await proxy.until(lambda: "Xena" not in proxy.seats, "end of the connection of Xena")
    with proxy.check("a player who is sent to another server meanwhile goes there"):
        await goes(here, "factions")
        began = time.monotonic()
        await here.act(("post_commands/named", ["Zoe"]))
        # BungeeCord does not hold back a move whose sender wants to know how it went.
        with at_most(3 if proxy.kind == "bungee" else 8):
            here = await proxy.at("Zoe", "minigames")
    with proxy.check("nobody is taken away later by a move that is over"):
        await asyncio.sleep(max(0, began + 5 - time.monotonic()) + QUIET)
        expect(factions.logins, logins, "logins on factions")
        expect([proxy.seats[name] for name in ("Zoe", "Yara")], [here, there], "places")
    with proxy.check("whoever goes back and forth arrives every time"):
        for server in ("factions", "minigames", "lobby"):
            await here.may_leave(await goes(here, server))
            with at_most(3):
                here = await proxy.at("Zoe", server)
    with proxy.check("a player whom the other server turns away stays"):
        logins, begun, minigames.kicks = factions.logins, minigames.logins, True
        run = await goes(here, "factions")
        # The note arrives once /send has run.
        await here.act(("post_commands/named", ["Zoe"]), ("post_commands/note", ["Sent"], "Zoe"))
        await here.next(ACTIONS_HERE)
        await here.may_leave(run)
        await proxy.until(lambda: minigames.logins > begun, "login of Zoe on minigames")
        await here.quiet()
        expect((proxy.seats["Zoe"], factions.logins), (here, logins), "place, logins on factions")
        minigames.kicks = False
    with proxy.check("their server keeps them no more, because one choice took another's place"):
        await chooses(here, "factions")
        with at_most(3):
            await proxy.at("Zoe", "factions")


@checks(8)
async def following(proxy):
    """-follow: Alice types a server command, goes to Cleo's server, and it runs there."""
    alice, minigames = proxy.clients["Alice"], proxy.servers["minigames"]
    typed = "tpa <p:n:Who? -follow>"

    async def follow_cleo(seat):
        await alice.command(typed)
        await seat.expect_typed(typed)
        return await seat.follow("Cleo", "tpa Cleo")

    with proxy.check("a followed command runs on the picked player's server"):
        await follow_cleo(proxy.seats["Alice"])
        there = await proxy.at("Alice", "minigames")
        command = unpack("qqUS?", await there.next(RUN_HERE))
        expect(command[1:], [0, id_of("Cleo"), "tpa Cleo", False])
    with proxy.check("a followed command is sent once, even after a reload"):
        await proxy.reload()
        await there.quiet()
    with proxy.check("following someone on the same server just runs the command"):
        request = await follow_cleo(there)
        command = unpack("qqUS?", await there.next(RUN_HERE))
        expect(command[1:], [request, id_of("Cleo"), "tpa Cleo", False])
        expect(proxy.seats["Alice"], there, "place of Alice")
    with proxy.check("a prompt that is open during a reload can still finish"):
        await alice.command("server <Where to?>")
        await there.expect_prompt("server <Where to?>")
        await proxy.reload()
        expect(await there.run("server factions"), (ACCEPTED, ""))
        here = await proxy.at("Alice", "factions")
    with proxy.check("a tag typed before the server has answered a reload is prompted"):
        proxy.servers["factions"].reports = False
        await proxy.reload()
        await alice.command("server <Where to?>")
        await here.expect_prompt("server <Where to?>")
        proxy.servers["factions"].reports = True
        await proxy.servers["factions"].report_again(here)
    with proxy.check("a server that turns the player away at the login is reported at once"):
        minigames.kicks = True
        request = await follow_cleo(here)
        with at_most(5):  # after 10 seconds it would be told anyway
            expect((await here.outcome(FOLLOW_RESULT, request))[0], CANNOT_JOIN)
        expect(proxy.seats["Alice"], here, "place of Alice")
        minigames.kicks = False
    with proxy.check("a player who cannot join stays, and the server is told"):
        minigames.stop_listening()
        request = await follow_cleo(here)
        with at_most(5):
            expect((await here.outcome(FOLLOW_RESULT, request))[0], CANNOT_JOIN)
        expect(proxy.seats["Alice"], here, "place of Alice")
    with proxy.check("no message ever reaches a client"):
        expect([c.name for c in proxy.clients.values() if c.leaked], [], "clients that got one")


@checks(15, bungee=2)
async def filters(proxy):
    """Which players a filter lists, and who answers for them."""
    _, alice = await proxy.join("Alice", "lobby")
    _, bob = await proxy.join("Bob", "factions")
    await proxy.join("Dan", "factions")
    await proxy.join("Cleo", "minigames")
    await proxy.join("Eve", "minigames")
    lobby, factions, minigames = proxy.servers.values()
    vip = "lpgvip;"

    with proxy.check("filters by one server, several servers or a group"):
        expect(await alice.names(where=["factions"]), ["Bob", "Dan"])
        expect(await alice.names(where=["Factions", "minigames"]), ["Bob", "Cleo", "Dan", "Eve"])
        expect(await alice.names(where=["games"], text="c"), ["Bob", "Cleo", "Dan"])
    with proxy.check("names a server that does not exist"):
        expect(await alice.page(where=["factions", "nowhere"]), "nowhere")
    with proxy.check("a filter that only names servers never leaves the proxy"):
        expect(lobby.asked + factions.asked + minigames.asked, [])
    if proxy.kind == "bungee":  # only Alice may join minigames there
        with proxy.check("a restricted server and its players stay hidden"):
            expect(await bob.names(), ["Alice", "Dan"])
            expect(list((await bob.servers())[0]), ["factions", "lobby"])
            request = await bob.follow("Cleo", "server lobby")
            expect((await bob.outcome(FOLLOW_RESULT, request))[0], GONE)
    with proxy.check("a typed command moves only players who may use /server"):
        for name, seat, target, result in (
                ("Bob", bob, "Alice", None), ("Bob", bob, "Dan", "tpa Dan"),
                ("Alice", alice, "Bob", "tpa Bob")):
            typed = "tpa <p:n:Who? -follow>"
            await proxy.clients[name].command(typed)
            await seat.expect_typed(typed)
            request = await seat.follow(target, f"tpa {target}")
            if result is None:
                code, reason = await seat.outcome(FOLLOW_RESULT, request)
                expect(code, MOVE_REFUSED)
                expect_in("may not use /server", reason)
                continue
            there = await proxy.at(name, "factions")
            command = unpack("qqUS?", await there.next(RUN_HERE))
            answers = request if there is seat else 0
            expect(command[1:], [answers, id_of(target), result, False])
        await proxy.clients["Alice"].command("server lobby")
        alice = await proxy.at("Alice", "lobby")
    with proxy.check("menu-commands does not get anyone around that"):
        typed = "send <p:n:Who? -follow>"  # Bob may not use it, so it goes to the server
        await proxy.clients["Bob"].command(typed)
        await bob.expect_typed(typed)
        request = await bob.follow("Alice", "send Alice")
        expect(await bob.outcome(FOLLOW_RESULT, request),
               (MOVE_REFUSED, "the player may not use /server"))
    if proxy.kind == "bungee":  # Velocity acts as if there were no such command
        with proxy.check("a command without the right to it is refused at once and never counts"):
            chat = proxy.clients["Bob"].chat
            for ask in ("server <Where to?>", "SERVER <Where to?>", "finished"):
                chat.clear()
                if ask != "finished":
                    await proxy.clients["Bob"].command(ask)
                else:
                    run, outcome = await bob.finish("server lobby")
                    expect(outcome, (ACCEPTED, ""))
                    expect(await bob.go(run), (CANCELLED, ""))
                await proxy.until(lambda: b"do not have permission" in b"".join(chat),
                                  f"answer to the command ({ask})")
                await bob.quiet()
            expect(proxy.seats["Bob"], bob, "place of Bob")
    with proxy.check("a server answers only for its own players"):
        lobby.who[vip], factions.who[vip], minigames.who[vip] = ["Alice"], ["Bob", "Cleo"], ["Eve"]
        expect(await alice.names(where=["games"], who=vip), ["Bob", "Eve"])
        expect((lobby.asked, factions.asked, minigames.asked),
               ([], [(QUERY, "Alice", vip)], [(QUERY, "Alice", vip)]))
    with proxy.check("pages reuse an answer, and a refresh does not"):
        expect(await alice.names(where=["games"], who=vip, offset=1), ["Eve"])
        expect(len(factions.asked), 1, "questions to factions")
        factions.who[vip] = ["Dan"]
        expect(await alice.names(where=["games"], who=vip, fresh=True), ["Dan", "Eve"])
    with proxy.check("a filter works without naming a server"):
        expect(await alice.names(who=vip, others=False), ["Alice", "Dan", "Eve"])
    with proxy.check("a click is checked against the whole filter"):
        dan = "Dan", "factions"
        expect(await alice.confirm("Dan", vip), dan)
        expect(await alice.confirm("Bob", vip), None)
        for server, found in (("factions", dan), ("Games", dan), ("minigames", None),
                              ("nowhere", None)):
            expect(await alice.confirm("Dan", vip, [server]), found, f"click for {server}")
    with proxy.check("a client that keeps its server from answering cannot silence it"):
        client, mallory = await proxy.join("Mallory", "minigames")
        mallory.muted = True
        for _ in range(3):
            page = await alice.page(who=vip, fresh=True)
            expect(([row.name for row in page.rows], page.silent), (["Dan", "Eve"], []))
            expect(await alice.confirm("Mallory"), ("Mallory", "minigames"))
        client.leave()
    with proxy.check("a silent server is left out and named"):
        minigames.answers = False
        with at_most(SILENCE):
            page = await alice.page(who=vip, fresh=True)
        expect(([row.name for row in page.rows], page.silent), (["Dan"], ["minigames"]))
    with proxy.check("a click has no answer if that player's server is silent"):
        with at_most(SILENCE):
            expect(await alice.confirm("Cleo"), UNANSWERED)
        minigames.answers = True

    crowd = [f"Player_{i:02}_{'x' * 6}" for i in range(48)]
    star = "\u2605"
    factions.labels = dict.fromkeys(crowd, star * 150) | {crowd[47]: star * 151}
    for player in crowd:
        await proxy.join(player, "factions")
    with proxy.check("a full page of the longest names is small enough for Paper"):
        page = await alice.page(where=["factions"], text="player")
        expect(([row.name for row in page.rows], page.total), (crowd[:45], 48))
        expect({row.label for row in page.rows}, {star * 150})
        if lobby.largest > SERVER_LIMIT:
            raise SmokeFailure(f"sent a message of {lobby.largest} bytes")
    with proxy.check("a formatted name that is too long is left out"):
        row = Listed(crowd[47], "factions", skin_of(crowd[47]), "")
        expect((await alice.page(text=crowd[47])).rows, [row])
    with proxy.check("a player who has left is no longer listed"):
        proxy.clients[crowd[47]].leave()
        await proxy.eventually(lambda: alice.names(text=crowd[47]), [])


@checks(6)
async def secrecy(proxy):
    """Hidden servers and servers behind a permission. Follows filters."""
    alice, bob = proxy.seats["Alice"], proxy.seats["Bob"]
    await proxy.reload(config="""
        groups: { games: [factions, minigames] }
        servers:
          lobby: { name: "<green>Lobby", icon: NETHER_STAR }
          factions: { hidden: true }
          minigames: { permission: net.games }
        """)

    with proxy.check("a hidden server stays hidden, also when it is named"):
        expect(await alice.names(), ["Cleo", "Eve"])
        expect(await alice.page(where=["factions"]), "factions", "unknown server")
        expect(await alice.confirm("Bob"), None)
    with proxy.check("a player on a hidden server cannot be asked"):
        request = await alice.ask("Bob")
        expect(await alice.outcome(ASK_RESULT, request), (NOT_THERE, ""))
    with proxy.check("players on the same server are always listed"):
        expect(await bob.names(text="dan"), ["Dan"])
    with proxy.check("a hidden server is not named to a player who is asked from there"):
        await bob.ask("Alice")
        expect((await alice.asked())[1:3], ("Bob", ""))
    with proxy.check("offers only the servers the player may know about, as the owner wrote them"):
        lobby = "<green>Lobby", "NETHER_STAR", True, 1
        servers = {"lobby": lobby, "minigames": ("minigames", "", True, 2)}
        expect(await alice.servers(), (servers, 2))
        expect(list((await bob.servers())[0]), ["lobby", "factions"], "servers for Bob")
    with proxy.check("completions name only those servers too"):
        offered = await alice.complete("server ")
        expect([name for name in offered if name in SERVERS], sorted(servers), "completions")


@checks(13, bungee=-7)
async def other_plugins(proxy):
    """What other plugins say to commands and moves."""
    alice, minigames = proxy.seats["Alice"], proxy.servers["minigames"]
    bungee = proxy.kind == "bungee"
    zoe, here = await proxy.join("Zoe", "lobby")
    yara, there = await proxy.join("Yara", "lobby")

    with proxy.check("a command that another plugin cancels is not said to run"):
        run, outcome = await alice.finish("server factions please", ("post_commands/away", ["Eve"]))
        expect(outcome, (ACCEPTED, ""))
        expect(await alice.go(run), (CANCELLED, ""))
        await alice.quiet()
        expect(proxy.seats["Eve"].server.name, "minigames", "server of Eve")
    with proxy.check("a command that another plugin leaves to the server is not called cancelled"):
        run, outcome = await alice.finish("server factions now", ("post_commands/away", ["Eve"]))
        expect(outcome, (ACCEPTED, ""))
        expect(await alice.go(run), (NOT_MINE, ""))
        await alice.quiet()
    with proxy.check("a command that another plugin changes runs as that one wants"):
        expect(await here.run("server anywhere"), (ACCEPTED, ""))
        here = await proxy.at("Zoe", "factions")
    with proxy.check("a command changed to one that the player may not use does not run"):
        # BungeeCord tells them so itself. On Velocity, it is as if there were no such command.
        expect(await alice.run("server staff"), (CANCELLED if bungee else NOT_MINE, ""))
    with proxy.check("an answer that looks like a prompt opens none"):
        await proxy.clients["Alice"].command("server <Where?>")
        await alice.expect_prompt("server <Where?>")
        run, _ = await alice.finish("server <Where?>")
        # For Velocity, no server can have such a name.
        expect(await alice.go(run), (ACCEPTED if bungee else CANCELLED, ""))
        await alice.quiet()
    with proxy.check("a command that fails is reported as if the player had typed it"):
        chat = proxy.clients["Alice"].chat = []
        await proxy.clients["Alice"].command("broken <Why?>")
        await alice.expect_prompt("broken <Why?>")
        run, _ = await alice.finish("broken today", ("post_commands/note", ["Hi"], "Zoe"))
        # BungeeCord does not say that it failed, so what is for a finished one runs as well.
        expect(await alice.go(run), (ACCEPTED if bungee else CANCELLED, ""))
        words = b"An internal error occurred" if bungee else b"An error occurred"
        await proxy.until(lambda: words in b"".join(chat), "word to the player")
        await proxy.until(lambda: "broken on purpose" in proxy.text(), "word on the console")
        if bungee:
            await here.next(ACTIONS_HERE)
        await here.quiet()
    if bungee:
        return  # its plugins cannot do the rest, or only if a waiting move makes way for them
    with proxy.check("a command with an argument that is wrong does not count as run"):
        chat.clear()
        run, _ = await alice.finish("server two words", ("post_commands/note", ["Hi"], "Zoe"))
        expect(await alice.go(run), (CANCELLED, ""))
        await proxy.until(lambda: b"Incorrect argument" in b"".join(chat), "word to the player")
        await alice.quiet()
        await here.quiet()
    with proxy.check("nor does it count for the same command that runs meanwhile"):
        runs = []
        for note in ("first", "second"):  # only the first piece fits
            await proxy.clients["Alice"].command("Puzzle <What?>")
            await alice.expect_prompt("Puzzle <What?>")
            run, _ = await alice.finish("Puzzle it", ("post_commands/note", [note], "Zoe"))
            runs.append(run)
        right = await alice.request(GO, "q", runs[0])
        await proxy.until(lambda: "piece of the puzzle waits" in proxy.text(), "first piece")
        wrong = await alice.request(GO, "q", runs[1])
        expect(await alice.outcome(RUN_RESULT, wrong), (CANCELLED, ""))
        expect(await alice.outcome(RUN_RESULT, right), (ACCEPTED, ""))
        expect(unpack("SHST", await here.next(ACTIONS_HERE))[3], ["first"])
        await here.quiet()
    with proxy.check("a command whose plugin leaves it to the server goes there"):
        await proxy.clients["Alice"].command("onward <Why?>")
        await alice.expect_prompt("onward <Why?>")
        longest = "onward " + "x" * 248  # with the slash, 256 characters
        run, _ = await alice.finish(longest)
        expect(await alice.go(run), (ACCEPTED, ""))
        await alice.expect_typed(longest)
    with proxy.check("a line that is too long to go there does not count as run"):
        chat.clear()
        await proxy.clients["Alice"].command("onward <Why?>")
        await alice.expect_prompt("onward <Why?>")
        run, _ = await alice.finish(longest + "x", ("post_commands/note", ["Hi"], "Zoe"))
        expect(await alice.go(run), (CANCELLED, ""))
        await proxy.until(lambda: b"An error occurred" in b"".join(chat), "word to the player")
        await proxy.until(lambda: "/onward of Alice is too long" in proxy.text(), "word about it")
        await alice.quiet()
        await here.quiet()
    with proxy.check("a move that another plugin denies does not take the place of one that waits"):
        run, _ = await here.finish("server lobby")
        expect(await here.go(run), (ACCEPTED, ""))
        await zoe.command("server minigames")
        await asyncio.sleep(1)  # nothing says when it has run
        await here.may_leave(run)
        with at_most(3):
            await proxy.at("Zoe", "lobby")
    with proxy.check("a player whom another plugin sends on from a refused login does not wait"):
        begun, minigames.kicks, minigames.decides = minigames.logins, True, asyncio.Event()
        await yara.command("server minigames")
        await proxy.until(lambda: minigames.logins > begun, "login of Yara on minigames")
        run, _ = await there.finish("server nowhere")
        expect(await there.go(run), (ACCEPTED, ""))
        minigames.decides.set()
        with at_most(3):
            there = await proxy.at("Yara", "factions")
    with proxy.check("being sent to where they already are lets no later move go at once"):
        begun = minigames.logins
        await yara.command("server minigames")
        await proxy.until(lambda: minigames.logins > begun, "login of Yara on minigames")
        for server in ("lobby", "factions"):
            run, _ = await there.finish(f"server {server}")
            expect(await there.go(run), (ACCEPTED, ""))
            await there.quiet()
            await there.may_leave(run)
            there = await proxy.at("Yara", server)


@checks(18)
async def actions(proxy):
    """Shared post-commands that run on the proxy or on the picked player's server."""
    alice, lobby = await proxy.join("Alice", "lobby")
    await proxy.join("Bob", "factions")
    await proxy.join("Cleo", "minigames")

    with proxy.check("runs on the proxy after the command has moved the player"):
        await alice.command("server <Where to?>")
        await lobby.expect_prompt("server <Where to?>")
        outcome = await lobby.run("server factions", ("post_commands/move", ["Cleo"]))
        expect(outcome, (ACCEPTED, ""))
        here = await proxy.at("Alice", "factions")
        cleo = await proxy.at("Cleo", "lobby")
    with proxy.check("runs on the server where the picked player is now"):
        path, values = "post_commands/there", [str(id_of("Cleo")), "VIP", "Al Ice"]
        expect(await here.act((path, values, "Cleo")), (ACCEPTED, ""))
        expect(unpack("SHST", await cleo.next(ACTIONS_HERE)),
               [path, command_hashes(proxy.presets)[path], "Alice", values])
    with proxy.check("leaves out a command that is not the same in its own copy of the file"):
        other = on_complete("send {0} factions", id="move", run_on="proxy")
        other = json.dumps({"post_commands": [other]}).encode()
        for path in ("post_commands/move", "post_commands/nothing"):
            expect(await here.act((path, ["Cleo"]), presets=other), (ACCEPTED, ""))
            said = f"{path} did not run: the server's copy of presets.json"
            await proxy.until(lambda: said in proxy.text(), "word about it")
        await here.quiet()
    with proxy.check("refuses values that do not fit the command"):
        for values in ([], ["Cleo lobby"], ["@a"]):
            expect_refused(await here.act(("post_commands/move", values)))
    with proxy.check("allow_args accepts an answer with several words"):
        outcome = await here.act(("post_commands/note", ["Cleo is here"], "Cleo"))
        expect(outcome, (ACCEPTED, ""))
        expect(unpack("SHST", await cleo.next(ACTIONS_HERE))[3], ["Cleo is here"])
    with proxy.check("a player's name has to be a single argument too"):
        hostile = "Eve permission set * true --"
        expect_refused(await here.act(("post_commands/named", [hostile])))
        expect(await here.act(("post_commands/named", ["Bob"])), (ACCEPTED, ""))
        await proxy.at("Bob", "minigames")
    with proxy.check("a command that the proxy does not have is named on the console"):
        for typo in ("post_commands/typo", "post_commands/slip"):
            expect(await here.act((typo, ["Cleo"])), (ACCEPTED, ""))
            await proxy.until(lambda: f"{typo} did not run" in proxy.text(), "word about it")
        await here.quiet()
    with proxy.check("a command with a delay runs where the picked player is by then"):
        await here.act(("post_commands/later", ["Hi"], "Cleo"))
        await proxy.clients["Cleo"].command("server factions")
        before, cleo = cleo, await proxy.at("Cleo", "factions")
        expect(unpack("SHST", await cleo.next(ACTIONS_HERE))[3], ["Hi"])
        expect(before.inbox, [], f"what reached {before}")
        await proxy.clients["Cleo"].command("server lobby")
        cleo = await proxy.at("Cleo", "lobby")
    with proxy.check("a command as the player is not for the next connection of the account"):
        await here.act(("post_commands/late", ["lobby"]))
        alice.leave()
        await proxy.until(lambda: "Alice" not in proxy.seats, "end of Alice's connection")
        alice, here = await proxy.join("Alice", "factions")
        said = "post_commands/late did not run: the player has left"
        await proxy.until(lambda: said in proxy.text(), "word about it")
        await here.quiet()
        expect(proxy.seats["Alice"], here, "place of Alice")
    with proxy.check("one server cannot start commands all the time"):
        half = [("post_commands/note", ["Hi"], "Cleo")] * 26
        await here.act(*half)
        expect_refused(await here.act(*half), "more than 50 commands within a second")
        await proxy.eventually(lambda: here.act(*half), (ACCEPTED, ""))
        for _ in half * 2:
            await cleo.next(ACTIONS_HERE)
        await cleo.quiet()
    with proxy.check("runs the commands of conditions and denied approvals"):
        await here.act(("conditional_post_commands/either/if_true", ["Bob"]))
        await proxy.at("Bob", "lobby")
        await here.act(("post_commands/away", ["Bob"]))
        await proxy.at("Bob", "factions")
        await here.act(("approval_gates/ask/on_deny", ["Bob"]))
        await proxy.at("Bob", "lobby")
    with proxy.check("waits for the delay"):
        began = time.monotonic()
        await here.act(("post_commands/slow", ["Bob"]))
        await proxy.at("Bob", "minigames")
        if time.monotonic() - began < 0.5:
            raise SmokeFailure("ran too early")
    with proxy.check("a command after one with a delay waits too"):
        began = time.monotonic()
        await here.act(("post_commands/slow", ["Bob"]), ("post_commands/note", ["Hi"], "Cleo"))
        await cleo.next(ACTIONS_HERE)
        if time.monotonic() - began < 0.5:
            raise SmokeFailure("ran too early")
    with proxy.check("runs as the player"):
        await here.act(("conditional_post_commands/either/if_true", ["Bob"]))
        await proxy.at("Bob", "lobby")
        await here.act(("post_commands/self", ["minigames"]))
        here = await proxy.at("Alice", "minigames")
    with proxy.check("with -follow, waits until the command has succeeded there"):
        for succeeded in (True, False):
            await alice.command("tpa <p:n:Who? -follow>")
            await here.expect_typed("tpa <p:n:Who? -follow>")
            await here.follow("Bob", "tpa Bob", ("post_commands/self", ["minigames"]))
            there = await proxy.at("Alice", "lobby")
            number = unpack("qqUS?", await there.next(RUN_HERE))[0]
            await there.quiet()
            expect(proxy.seats["Alice"], there, "place of Alice before the command has run")
            await there.send(RAN_HERE, pack("q?", number + 1, True))
            await there.quiet()
            expect(proxy.seats["Alice"], there, "place of Alice after a foreign number")
            await there.send(RAN_HERE, pack("q?", number, succeeded))
            if succeeded:
                here = await proxy.at("Alice", "minigames")
        await there.quiet()
        expect(proxy.seats["Alice"], there, "place of Alice after the command failed")
    with proxy.check("a broken presets.json keeps the last good one"):
        broken = {"id": "x", "command": "a", "execute_as": "player", "run_on": "{0.server}"}
        await proxy.expect_reload_refused(
            "post_commands/x", "run_on", presets=json.dumps({"post_commands": [broken]}).encode())
        await there.act(("post_commands/slow", ["Cleo"]))
        await proxy.at("Cleo", "minigames")
    with proxy.check("a reload hands out the new presets.json"):
        await there.uses_presets()
        old, moved = proxy.presets, on_complete("send {0} factions", id="move", run_on="proxy")
        new = json.dumps({"post_commands": [moved]}).encode()
        await proxy.reload(presets=new)
        expect(there.presets, hashlib.sha256(new).digest(), "hash in the greeting")
        expect(await there.shared_presets(), new)
    with proxy.check("the commands of the old one run until a server can use the new one"):
        await there.uses_presets("prompts/x: type is missing")
        said = "lobby cannot use the shared presets: prompts/x: type is missing"
        await proxy.until(lambda: said in proxy.text(), "word about it")
        await there.act(("post_commands/move", ["Cleo"]), presets=old)
        await proxy.at("Cleo", "lobby")
        await there.uses_presets()
        await there.act(("post_commands/move", ["Cleo"]), presets=old)
        said = "post_commands/move did not run: the server's copy of presets.json"
        await proxy.until(lambda: said in proxy.text(), "word about it")
        await there.act(("post_commands/move", ["Cleo"]))
        await proxy.at("Cleo", "factions")


@checks(16)
async def approvals(proxy):
    """Asking a player on another server, while people move and leave."""
    alice, lobby = await proxy.join("Alice", "lobby")
    bob, there = await proxy.join("Bob", "factions")
    _, cleo = await proxy.join("Cleo", "minigames")
    factions, minigames = proxy.servers["factions"], proxy.servers["minigames"]

    async def expect_decision(seat, request, decision):
        expect(await seat.outcome(ASK_RESULT, request), (decision, ""), "decision")

    with proxy.check("ignores an answer from someone else"):
        request = await lobby.ask("Bob")
        question = await there.asked()
        expect(question[1:4], ("Alice", "lobby", "Trade?"))
        if not 29_000 < question.millis <= 30_000:
            raise SmokeFailure(f"{question.millis} ms left of 30 s")
        await cleo.decide(question, YES)
        await cleo.sync()
        await lobby.quiet()
    with proxy.check("a yes crosses servers"):
        await there.decide(question, YES)
        await expect_decision(lobby, request, YES)
    with proxy.check("a no and a busy cross servers"):
        for decision in (NO, BUSY):
            request = await lobby.ask("bob")
            await there.decide(await there.asked(), decision)
            await expect_decision(lobby, request, decision)
    with proxy.check("asks again after a server change, with the time that is left"):
        request = await lobby.ask("Bob")
        first = await there.asked()
        await asyncio.sleep(1)
        await bob.command("server minigames")
        there = await proxy.at("Bob", "minigames")
        second = await there.asked()
        expect(second[:4], first[:4])
        if not 0 < second.millis < first.millis - 900:
            raise SmokeFailure(f"{second.millis} ms left of {first.millis} ms")
        await there.decide(second, YES)
        await expect_decision(lobby, request, YES)
    with proxy.check("a player who is vanished on the next server is not asked again"):
        factions.hidden.add("Bob")
        request = await lobby.ask("Bob")
        await there.asked()
        await bob.command("server factions")
        there = await proxy.at("Bob", "factions")
        await expect_decision(lobby, request, NOT_THERE)
        await there.quiet()
        factions.hidden.clear()
        await factions.report_again(there)
    with proxy.check("a question waits while the server cannot show it"):
        proxy.servers["lobby"].reports = False
        request = await lobby.ask("Bob")
        question = await there.asked()
        await bob.command("server lobby")
        away = await proxy.at("Bob", "lobby")
        await away.quiet()
        await lobby.quiet()
        await bob.command("server minigames")
        there = await proxy.at("Bob", "minigames")
        expect((await there.asked()).id, question.id)
        await there.decide(question, YES)
        await expect_decision(lobby, request, YES)
        proxy.servers["lobby"].reports = True
    with proxy.check("times out on both sides"):
        request = await lobby.ask("Bob", seconds=1)
        question = await there.asked()
        await expect_decision(lobby, request, TIMED_OUT)
        await there.expect_withdrawn(question)
    with proxy.check("a cancelled question cannot be answered"):
        request = await lobby.ask("Bob")
        question = await there.asked()
        await lobby.send(ASK_CANCEL, pack("q", request))
        await there.expect_withdrawn(question)
        await there.decide(question, YES)
        await there.sync()
        await lobby.quiet()
    with proxy.check("another server cannot cancel a question"):
        request = await lobby.ask("Bob")
        question = await there.asked()
        await cleo.send(ASK_CANCEL, pack("q", request))
        await cleo.sync()
        await there.decide(question, YES)
        await expect_decision(lobby, request, YES)
    with proxy.check("a reload of the proxy part ends open questions"):
        await lobby.ask("Bob")
        question = await there.asked()
        await proxy.reload()
        await there.expect_withdrawn(question)
        await there.decide(question, YES)
        await there.quiet()
        # For Alice's server, the new greeting already means that nobody will answer.
        await lobby.quiet()
    with proxy.check("withdraws a question when the asker asks again or moves"):
        await lobby.ask("Bob")
        question = await there.asked()
        await lobby.ask("Cleo")
        await there.expect_withdrawn(question)
        question = await cleo.asked()
        await alice.command("server factions")
        await cleo.expect_withdrawn(question)
        here = await proxy.at("Alice", "factions")
    with proxy.check("an empty server that is up is not marked as down"):
        async def empty():
            return (await here.servers())[0]["lobby"]

        await proxy.eventually(empty, ("lobby", "", True, 0))
    with proxy.check("a vanished player looks like one who is offline"):
        minigames.hidden.add("Bob")
        await minigames.report_again(there)
        for name in ("Bob", "Nobody"):
            await expect_decision(here, await here.ask(name), NOT_THERE)
        await there.quiet()
        minigames.hidden.clear()
    with proxy.check("a question ends when the player who is asked vanishes"):
        await minigames.report_again(there)
        request = await here.ask("Bob")
        question = await there.asked()
        minigames.hidden.add("Bob")
        await minigames.report_again(there)
        await expect_decision(here, request, NOT_THERE)
        await there.expect_withdrawn(question)
        minigames.hidden.clear()
    with proxy.check("a question follows a player who has just left"):
        await bob.command("server factions")
        await proxy.at("Bob", "factions")
        proxy.servers["lobby"].reports = False
        await bob.command("server lobby")
        there = await proxy.at("Bob", "lobby")
        await expect_decision(here, await here.ask("Bob"), NOT_THERE)
        # Only the server they left may ask like this.
        await expect_decision(cleo, await cleo.ask("Bob", just_left=True), NOT_THERE)
        request = await here.ask("Bob", just_left=True)
        await here.quiet()
        await there.quiet()
        await proxy.servers["lobby"].report(there)
        await there.asked()
    with proxy.check("ends when the player who is asked leaves"):
        bob.leave()
        await expect_decision(here, request, NOT_THERE)


@checks(2)
async def broken_start(proxy):
    """The proxy has started with a config.yml that it cannot read."""
    proxy.greets = False
    dave, seat = await proxy.join("Dave", "lobby")

    with proxy.check("greets nobody after a start with a broken config.yml"):
        await proxy.console("cmdpproxy status", lambda t: "config.yml" in t)
        await seat.quiet()
        expect(seat.greeting, None, "greeting")
    with proxy.check("greets everyone once the file is repaired"):
        await proxy.reload(config="")
        expect(await seat.names(others=False), ["Dave"])
    dave.leave()


@checks(16)
async def owner(proxy):
    """Servers that are not linked, the settings, and what the owner is told about them."""
    lobby, factions, minigames = proxy.servers.values()
    factions.refuses, minigames.plugin = OTHER_VERSION, False

    with proxy.check("status says where nobody is"):
        await proxy.expect_status(**dict.fromkeys(SERVERS, "nobody there, cannot check"))
    player, alice = await proxy.join("Alice", "lobby")
    bob, _ = await proxy.join("Bob", "factions")
    cleo, bare = await proxy.join("Cleo", "minigames")
    with proxy.check("status explains each server"):
        await alice.uses_presets("Syntax.Template differs")
        await proxy.expect_status(
            lobby="linked.*Syntax.Template differs", factions="different version",
            minigames=re.escape("no answer (plugin missing?)"))
    with proxy.check("a player without the permission cannot use /cmdpproxy"):
        session = alice.session
        for line in ("cmdpproxy status", "cmdpproxy reload"):
            await player.command(line)
            # Velocity acts as if there were no such command, and passes it on.
            await proxy.until(lambda: player.chat or alice.typed, f"reaction to /{line}")
            await asyncio.sleep(QUIET)
            shown = b"".join(player.chat).decode(errors="replace")
            expect([name for name in SERVERS if name in shown], [], "servers in the reply")
            expect(alice.session, session, "session, which a reload would change")
            player.chat.clear()
            alice.typed.clear()
    with proxy.check("a player with the permission can use it"):
        await bob.command("cmdpproxy status")
        await proxy.until(lambda: all(name.encode() in b"".join(bob.chat) for name in SERVERS),
                          "status in the chat of Bob")
    with proxy.check("does not list players of servers that are not linked"):
        expect(await alice.names(), [])
    with proxy.check("proxy commands work as before on a server without the plugin"):
        await cleo.command("server <Where to?>")
        await cleo.reply()
        await bare.quiet()
    with proxy.check("lists such players if the owner allows it"):
        # Bob's server answers, with another version. Cleo's still might, so Cleo has to wait.
        await proxy.reload(config="show-unreported-players: true\n"
                                  "servers: { minigames: {}, Lobby: { icon: BEACON } }")
        await proxy.eventually(alice.names, ["Bob"])
        await proxy.eventually(alice.page, Page([
            Listed("Bob", "factions", "", ""), Listed("Cleo", "minigames", "", "")], 2, []))
        expect(await alice.confirm("Cleo"), ("Cleo", "minigames"))
    with proxy.check("such players do not pass a filter, because nobody can check it"):
        expect(await alice.names(who="lpgvip;"), [])
        expect(await alice.confirm("Cleo", "lpgvip;"), None)
    with proxy.check("servers have the order in which the owner wrote them"):
        servers = (await alice.servers())[0]
        expect(list(servers), ["minigames", "lobby", "factions"])
        expect(servers["lobby"][1], "BEACON", "icon")
    with proxy.check("reports a wrong key"):
        minigames.plugin, minigames.knows_key = True, False
        await proxy.reload()
        await proxy.expect_status(minigames="wrong or missing key")
    with proxy.check("a server that was fixed links without a reload of the proxy"):
        minigames.knows_key = True
        await minigames.greeted(bare, bare.greeting)
        await proxy.expect_status(minigames="linked")
        expect(await bare.names(), ["Alice", "Bob"])
        minigames.refuses = SWITCHED_OFF
        await minigames.greeted(bare, bare.greeting)
        await proxy.expect_status(minigames="switched off in its config.yml")
        minigames.refuses = None
        await minigames.greeted(bare, bare.greeting)
        await proxy.expect_status(minigames="linked")
    with proxy.check("never sends more than Paper accepts"):
        await proxy.reload(config=f"servers: {{ lobby: {{ name: {'x' * SERVER_LIMIT} }} }}")
        await alice.request(LIST_SERVERS, "ii", 0, 45)
        await alice.quiet()
        await proxy.until(lambda: "too large to send" in proxy.text(), "warning in the console")
        if lobby.largest > SERVER_LIMIT:
            raise SmokeFailure(f"sent a message of {lobby.largest} bytes")
    with proxy.check("reports missing forwarding and a link that is switched off"):
        minigames.refuses, factions.refuses = OTHER_ID, SWITCHED_OFF
        await proxy.reload()
        await proxy.expect_status(minigames="player forwarding is off, so UUIDs differ",
                                  factions="switched off in its config.yml")
    with proxy.check("a broken config.yml keeps the last good one"):
        await proxy.reload(config="servers: { factions: { hidden: true } }")
        await proxy.expect_reload_refused(config="menu-commands: [")
        await proxy.expect_reload_refused("hiden", config="servers: { factions: { hiden: true } }")
        expect(list((await alice.servers())[0]), ["lobby", "minigames"])
    with proxy.check("names what looks like a mistake until it is corrected"):
        lacks = "servers this proxy does not have: survival"
        typo = "fields that mean nothing: post_commands/note/runon"
        note = on_complete("say {0}", id="note", runon="proxy")
        await proxy.reload(config="servers: { survival: { hidden: true } }",
                           presets=json.dumps({"post_commands": [note]}).encode())
        # The reload names both as well. Of the status, that comes after the servers.
        await proxy.console("cmdpproxy status",
                            lambda t: all(word in t.partition("lobby: linked")[2]
                                          for word in (typo, lacks)))
        said = await proxy.add_server("survival", typo)
        # Once the second status is there, the first one is complete.
        said += await proxy.console("cmdpproxy status\ncmdpproxy status",
                                    lambda t: t.count(typo) == 2)
        expect_in("survival: nobody there, cannot check", said)
        expect(lacks in said, False, "still says so")
        expect(list((await alice.servers())[0]), ["factions", "lobby", "minigames"])
    with proxy.check("runs a command that is on menu-commands"):
        expect(alice.menus, ["server"])
        expect(await alice.run("server minigames"), (ACCEPTED, ""))
        await proxy.at("Alice", "minigames")


def on_complete(command, **fields):
    return {"command": command, "execution_policy": "on_complete", "execute_as": "console"} | fields


PRESET_FILE = {
    "post_commands": [
        on_complete("send {0} lobby", id="move", run_on="proxy"),
        on_complete("send {0} factions", id="away", run_on="proxy"),
        on_complete("send {0} minigames", id="slow", run_on="proxy", delay_ticks=10),
        on_complete("send {player} minigames", id="named", run_on="proxy"),
        on_complete("server {0}", id="self", run_on="proxy", execute_as="player"),
        on_complete("server {0}", id="late", run_on="proxy", execute_as="player", delay_ticks=30),
        on_complete("sned {0} lobby", id="typo", run_on="proxy"),
        on_complete("sned {0} lobby", id="slip", run_on="proxy", execute_as="player"),
        on_complete("lp user {0.uuid} parent add {1:upper} %player_name%", id="there",
                    run_on="{0.server}"),
        on_complete("say {0}", id="note", run_on="{0.server}", allow_args=True),
        on_complete("say {0}", id="later", run_on="{0.server}", delay_ticks=20),
        on_complete("say {0}", id="here"),
    ],
    "conditional_post_commands": [{
        "id": "either",
        "condition": "{0} == 1",
        "if_true": {"command": "send {0} lobby", "execute_as": "console", "run_on": "proxy"},
        "if_false": {"command": "say no", "execute_as": "console"},
    }],
    "approval_gates": [
        {"id": "ask", "on_deny": on_complete("send {0} lobby", run_on="proxy")},
    ],
}
SMALL_PRESETS = json.dumps(PRESET_FILE).encode()
# Just under 1 MiB, the most that the plugin accepts. Random, so that no part looks like another.
FULL_PRESETS = json.dumps(
    PRESET_FILE | {"filler": random.Random(1).randbytes(523_000).hex()}).encode()

# How a proxy is set up: the plugin's own files, how servers know their players, and who may do
# what. BungeeCord reads that in its config.yml. On Velocity it takes another plugin, and here that
# is PermissionProbe.
Setup = namedtuple(
    "Setup", "config presets key forwarding secret_in_environment restricted bungee_rights"
             " velocity_rights others",
    defaults=("", SMALL_PRESETS, None, "modern", False, (), "", "", ""))
CASES = {
    "commands": ([pickers, clicks, commands, messages, following],
                 Setup(config="menu-commands: []", presets=FULL_PRESETS)),
    "filters": ([filters, secrecy, other_plugins], Setup(
        config="groups: { games: [factions, minigames] }\nmenu-commands: [server, send]",
        restricted=("minigames",),
        bungee_rights="""disabled_commands: [send]
groups: { Alice: [games], Zoe: [games] }
permissions:
  default: []
  games: [probe.server, net.games, bungeecord.server.minigames]
""",
        velocity_rights="Alice=net.games\nBob=-velocity.command.server\n",
        others="cancels=server factions please\npasses=server factions now\n"
               "changes=server anywhere -> server factions; server staff -> glist\n"
               "denies=Zoe minigames\nredirects=factions\n")),
    "actions": ([leaving, actions], Setup(secret_in_environment=True)),
    "approvals": ([approvals], Setup(forwarding="legacy")),
    # A permission plugin can take the console's rights away. /cmdpproxy has to work all the same.
    "owner": ([broken_start, owner], Setup(
        config="servers: [", key="chosen by the owner",
        bungee_rights="""groups: { Bob: [admin] }
permissions:
  default: [bungeecord.command.server]
  admin: [promptproxy.admin]
""",
        velocity_rights="Bob=promptproxy.admin\nconsole=-promptproxy.admin\n")),
}


# ---- Running them ----------------------------------------------------------------------------


async def exercise(proxy, parts):
    for part in parts:
        before = len(proxy.passed)
        await part(proxy)
        expect(len(proxy.passed) - before, part.checks[proxy.kind],
               f"number of checks in {part.__name__}")


def label(kind, version, case):
    return f"{kind} on Minecraft {version}, {case}"


def log_file(options, kind, version, case):
    return options.logs / f"{kind}-{version}-{case}.log"


async def run_case(options, jars, plugin, probe, kind, version, case):
    """Runs one case on a proxy of its own and returns the number of checks that passed."""
    parts, setup = CASES[case]
    log_file(options, kind, version, case).unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="commandprompter-proxy-") as temp:
        proxy = Proxy(kind, version, setup)
        try:
            await proxy.start(options.java, jars[kind], plugin, Path(temp),
                              log_file(options, kind, version, case), probe)
            await exercise(proxy, parts)
        except Exception as error:
            text = reason(error)
            if proxy.passed and not text.startswith("check "):
                text = f'after "{proxy.passed[-1]}": {text}'
            raise SmokeFailure(text) from error
        finally:
            await proxy.stop()
    return len(proxy.passed)


async def run_all(cases, run, at_once, limit):
    """Runs every case, a few at a time, and returns why the others failed, by case.

    All of them together have the given number of seconds.
    """
    slots = asyncio.Semaphore(at_once)
    failures = dict.fromkeys(cases, f"did not finish within the {limit} s for the whole run")

    async def one(case):
        async with slots:
            began = time.monotonic()
            try:
                passed = await run(*case)
            except Exception as error:
                failures[case] = reason(error)
                print(f"FAILED {label(*case)}: {reason(error)}", file=sys.stderr, flush=True)
            else:
                del failures[case]
                took = time.monotonic() - began
                print(f"{label(*case)}: {passed} checks in {took:.1f} s", flush=True)

    tasks = [asyncio.create_task(one(case)) for case in cases]
    try:
        await asyncio.wait(tasks, timeout=limit)
    finally:
        # Also when CI cancels the job. Every case stops its own proxy.
        for task in tasks:
            task.cancel()
        await asyncio.wait(tasks)
    return failures


def download(url, attempts=3):
    request = urllib.request.Request(url, headers={"User-Agent": "proxy-smoke-test/1.0"})
    for attempt in range(1, attempts + 1):
        print(f"Downloading {url}", flush=True)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.read()
        except (OSError, HTTPException) as error:
            if attempt == attempts:
                raise SmokeFailure(f"Could not download {url}: {error}") from error
            time.sleep(attempt * 2)


def pinned_jar(pin, cache, offline):
    """The jar from the cache. Downloads it if it is missing or damaged."""
    path = cache / pin.file
    if path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == pin.sha256:
        return path
    if offline:
        raise SmokeFailure(f"Missing or invalid jar {path}. Retry without --offline")
    jar = download(pin.url)
    actual = hashlib.sha256(jar).hexdigest()
    if actual != pin.sha256:
        raise SmokeFailure(f"Checksum mismatch for {pin.url}: expected {pin.sha256}, got {actual}")
    cache.mkdir(parents=True, exist_ok=True)
    # Replaced in one step, so a run that is stopped here leaves no partial jar.
    with tempfile.NamedTemporaryFile(dir=cache, prefix=pin.file, delete=False) as part:
        part.write(jar)
    os.replace(part.name, path)
    return path


def check_plugin(plugin):
    with ZipFile(plugin) as jar:
        for name in ("velocity-plugin.json", "bungee.yml"):
            if name not in jar.namelist():
                raise SmokeFailure(f"{plugin} has no {name}, so a proxy would not load it")


def selected(words):
    """Every case on every proxy and Minecraft version, or those that match all words."""
    # By case first, so that the slow ones do not all come last.
    cases = [(kind, version, case) for case in CASES for version in MINECRAFT for kind in PROXIES]
    found = [case for case in cases if all(word in case for word in words)]
    if not found:
        raise SmokeFailure(f"No case matches {' '.join(words)}")
    return found


def stop_on_signals():
    """Lets a cancelled CI job or a closed terminal stop everything as a failed check does."""
    with contextlib.suppress(AttributeError, NotImplementedError):  # Windows has no such signals
        for number in (signal.SIGTERM, signal.SIGHUP):
            if signal.getsignal(number) is not signal.SIG_IGN:  # which is what nohup wants
                asyncio.get_running_loop().add_signal_handler(number, asyncio.current_task().cancel)


async def run_proxies(options):
    """Returns whether every case passed."""
    stop_on_signals()
    check_plugin(options.plugin)
    cases = selected(options.only)
    options.logs.mkdir(parents=True, exist_ok=True)
    jars = {kind: pinned_jar(PROXIES[kind], options.cache, options.offline).resolve()
            for kind in dict.fromkeys(kind for kind, _, _ in cases)}
    plugin, probe = options.plugin.resolve(), options.probe.resolve()
    print(f"Testing {plugin.name}: {len(cases)} proxies, {options.at_once} at once", flush=True)

    began = time.monotonic()
    failures = await run_all(
        cases, lambda *case: run_case(options, jars, plugin, probe, *case),
        options.at_once, options.limit)
    for case, why in failures.items():
        log = log_file(options, *case)
        print(f"\n{label(*case)}\n  {why}\n  Console: {log}", file=sys.stderr)
        if log.is_file():
            with log.open(errors="replace") as console:
                print("".join("  | " + line for line in deque(console, 30)), file=sys.stderr)
    passed = len(cases) - len(failures)
    print(f"{passed} of {len(cases)} passed in {time.monotonic() - began:.0f} s", flush=True)
    return not failures


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--probe", type=Path, required=True, help="the jar of probeJar")
    parser.add_argument("--logs", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True, help="where the proxy jars are kept")
    parser.add_argument("--offline", action="store_true", help="never download a proxy jar")
    parser.add_argument("--at-once", type=int, help="proxies at the same time",
                        default=max(2, min(8, os.cpu_count() or 2)))
    parser.add_argument("--limit", type=int, default=RUN_LIMIT, help="seconds for the whole run")
    parser.add_argument("only", nargs="*", help="such as: velocity 26.3 filters")
    options = parser.parse_args()
    if sys.version_info < (3, 11):
        parser.error("Python 3.11 or newer is required")
    try:
        passed = asyncio.run(run_proxies(options))
    except (OSError, BadZipFile, SmokeFailure) as error:
        parser.exit(1, f"Proxy smoke failed: {error}\n")
    except asyncio.CancelledError:
        parser.exit(1, "Proxy smoke was cancelled\n")
    if not passed:
        parser.exit(1, "Proxy smoke failed\n")


if __name__ == "__main__":
    main()
