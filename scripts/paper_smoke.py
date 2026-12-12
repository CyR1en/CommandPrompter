"""Run packaged CommandPrompter against disposable, loopback-only Paper servers."""

import argparse
from collections import deque
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from zipfile import BadZipFile, ZipFile


SERVER_PROPERTIES = """server-ip=127.0.0.1
server-port=0
enable-query=false
enable-rcon=false
enable-status=false
management-server-enabled=false
white-list=true
online-mode=true
max-players=1
generate-structures=false
view-distance=2
simulation-distance=2
"""
ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
FAILURE = re.compile(
    r"\b(?:ERROR|FATAL|SEVERE)\b|Exception in thread|NoClassDefFoundError|LinkageError"
    r"|Failed to (?:enable CommandPrompterPaper|reload:)|Unknown or incomplete command"
)


class SmokeFailure(Exception):
    pass


def plugin_version(plugin):
    with ZipFile(plugin) as jar:
        metadata = jar.read("paper-plugin.yml").decode()
        version = re.search(r"""(?m)^version: *['"]?([\w.+-]+)['"]? *$""", metadata)
        if "name: CommandPrompterPaper" not in metadata or not version:
            raise SmokeFailure(f"Invalid CommandPrompter metadata in {plugin}")
        jar.getinfo("dev/cyr1en/promptpaper/CommandPrompter.class")
        return version[1]


def prepare(root, plugin):
    (root / "server.properties").write_text(SERVER_PROPERTIES)
    (root / "eula.txt").write_text("eula=true\n")
    metrics = root / "plugins/bStats"
    metrics.mkdir(parents=True)
    (metrics / "config.yml").write_text("enabled: false\n")
    shutil.copyfile(plugin, root / "plugins" / plugin.name)


def send(process, command):
    process.stdin.write((command + "\n").encode())
    process.stdin.flush()


def exercise(process, log, pin, version, startup=240, command=30, shutdown=60):
    # The child writes directly to disk. It can always drain its logger, even on an error
    # or during shutdown, when the harness is no longer reading output.
    with log.open("rb") as output:
        def expect(phase, pattern, deadline):
            while time.monotonic() < deadline:
                position = output.tell()
                raw = output.readline()
                if not raw.endswith(b"\n"):
                    output.seek(position)
                    if process.poll() is None:
                        time.sleep(0.1)
                        continue
                    # The JVM may have flushed its last line between the read and exit.
                    raw = output.readline()
                if not raw:
                    if pattern is None and process.returncode == 0:
                        return
                    raise SmokeFailure(f"Paper exited with {process.returncode} during {phase}")
                line = ANSI.sub("", raw.decode(errors="replace")).strip()
                if FAILURE.search(line):
                    raise SmokeFailure(f"{phase} failed: {line}")
                if pattern is not None and re.search(pattern, line):
                    print(f"[{pin}] {phase}: {line}", flush=True)
                    return
                if "CommandPrompterPaper disabled." in line:
                    raise SmokeFailure(f"Unexpected plugin disable during {phase}")
            raise SmokeFailure(f"Timeout during {phase}")

        until_ready = time.monotonic() + startup
        plugin = re.escape(f"CommandPrompterPaper v{version}")
        expect("server build", rf"\bPaper (?:version )?{re.escape(pin)}\b", until_ready)
        expect("loopback", r"Starting Minecraft server on 127\.0\.0\.1:\d+", until_ready)
        expect("enable", plugin + r" enabled\.$", until_ready)
        expect("startup", r"\bDone \([\d.]+s\)!", until_ready)

        for phase, action, reply in [
            ("version", "commandprompter version", plugin + "$"),
            ("reload", "commandprompter reload", r"Configuration reloaded\.$"),
            ("version after reload", "commandprompter version", plugin + "$"),
        ]:
            send(process, action)
            expect(phase, reply, time.monotonic() + command)

        send(process, "stop")
        until_stopped = time.monotonic() + shutdown
        expect("disable", r"CommandPrompterPaper disabled\.$", until_stopped)
        expect("shutdown", None, until_stopped)


def cleanup(process, grace=10):
    """Only signal and reap the exact JVM we launched. Never search for Java processes."""
    if process.poll() is not None:
        return
    try:
        send(process, "stop")
        process.wait(timeout=grace)
        return
    except (OSError, subprocess.TimeoutExpired):
        pass
    process.terminate()
    try:
        process.wait(timeout=grace)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=grace)


def run_server(java, server, plugin, version, logs):
    pin = server.stem.removeprefix("paper-")
    log = logs / f"paper-{pin}.log"
    print(f"Testing {plugin.name} on Paper {pin}. Console: {log}", flush=True)
    # Keep only Paperclip downloads and patched libraries between runs. Every world, plugin
    # configuration, EULA file and server property belongs to this invocation.
    command = [
        java, "-Xms256M", "-Xmx1024M", "-XX:ActiveProcessorCount=2",
        "-Dterminal.jline=false", "-Dterminal.ansi=false",
        f"-DbundlerRepoDir={server.parent / server.stem}",
        "-jar", str(server), "--nogui",
    ]
    try:
        with tempfile.TemporaryDirectory(prefix="commandprompter-paper-") as temp:
            root = Path(temp)
            prepare(root, plugin)
            with log.open("wb") as console, subprocess.Popen(
                command, cwd=root, stdin=subprocess.PIPE, stdout=console,
                stderr=subprocess.STDOUT, start_new_session=True,
            ) as process:
                try:
                    exercise(process, log, pin, version)
                finally:
                    cleanup(process)
    except (SmokeFailure, OSError, subprocess.TimeoutExpired) as error:
        if log.is_file():
            with log.open(errors="replace") as console:
                print("".join(deque(console, 80)), file=sys.stderr)
        raise SmokeFailure(f"Paper {pin}: {error}. See {log}") from error
    print(f"[{pin}] Clean shutdown (exit 0)", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--logs", type=Path, required=True)
    parser.add_argument("servers", nargs="+", type=Path)
    args = parser.parse_args()
    if os.environ.get("PAPER_SMOKE_EULA") != "true":
        parser.error("Live Paper runs require explicit PAPER_SMOKE_EULA=true (see docs/paper-smoke.md)")
    try:
        version = plugin_version(args.plugin)
        args.logs.mkdir(parents=True, exist_ok=True)
        for server in args.servers:
            run_server(args.java, server.resolve(strict=True), args.plugin, version, args.logs)
    except (OSError, KeyError, BadZipFile, SmokeFailure) as error:
        parser.exit(1, f"Paper smoke failed: {error}\n")


if __name__ == "__main__":
    # Let cancellation from CI run the same child cleanup as a failed assertion.
    def interrupt(signum, frame):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, interrupt)
    main()
