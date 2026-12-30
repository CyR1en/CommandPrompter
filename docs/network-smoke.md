# Network smoke tests

This test puts the packaged CommandPrompter JAR on small real networks: a Velocity or BungeeCord proxy with two real Paper or Folia servers behind it. Only the players are simulated. They connect to the proxy like a real client, type commands, click in menus, press the buttons of dialogs and questions, and read the chat. So it covers what [the proxy test](proxy-smoke.md) and [the Paper test](paper-smoke.md) cannot: that both halves of the plugin and the real servers fit together.

It does not check what a screen looks like in the game client, and it uses no Bedrock players.

## Run locally

Use JDK 25 and Python 3.11 or newer. Read the [Minecraft EULA](https://aka.ms/MinecraftEULA) first. The test runs servers only if you accept it with this variable. `build` and `check` never start one.

```sh
PAPER_SMOKE_EULA=true ./gradlew :prompt-paper:networkSmoke
```

It builds the shadow JAR and runs 10 networks, two at a time: both proxies with Paper 26.1.2, 26.2, 26.3 and 26.4.1, Velocity with Folia 26.1.2, and BungeeCord with Folia 26.3. That takes about four and a half minutes. Each server gets 1 GiB of heap and two processors, so plan for 5 GiB of memory. The first run also downloads and unpacks the servers.

To run less, name what you want. A word is a proxy, a Minecraft version, `paper` or `folia`, or a part. Networks have to match every word. This way you also get the two other pairs of a proxy and Folia. `linking` always runs first, because nothing works before it.

```sh
PAPER_SMOKE_EULA=true ./gradlew :prompt-paper:networkSmoke \
  -PnetworkSmokeOnly="velocity 26.3 folia following approvals"
```

`-PnetworkSmokePlugin=<jar>` tests an existing package.

| Part | What it checks |
| --- | --- |
| `linking` | What both consoles, `/cmdpproxy status` and `/cmdp doctor` say before and after `network.key` is copied, and that `/cmdp reload` is enough |
| `menus` | Players of the other server with name, server and skin, search, filters, clicks on someone who has just gone, and modified clients that try to stay out of it |
| `servers` | The server picker as a menu and in a dialog, also with a server that is down |
| `commands` | Which side runs a finished command, typed or started by a menu, and that nothing is lost on a slow server |
| `following` | `-follow` to the other server, and every way it can fail |
| `approvals` | Questions to a player on the other server: yes, no, no answer, and people who move or leave |
| `shared` | The network's `presets.json`, `run_on`, and a new or broken file |
| `api` | What other plugins get from `PromptNetwork` |
| `trouble` | A reload in the middle, messages that do not get through, a server that is switched off, and one that is killed |
| `restarts` | A server that starts without the plugin, and one that cannot link at first |
| `crowd` | A full page with 45 players of another server, and the next page |
| `alone` | A server without a proxy |

The last three start servers again or need many players. By default they run only on the networks that `SLOW_PARTS` lists. If you name one, it runs on every network you selected.

After every check, no console may have printed a warning, an error or a stack trace that the check did not expect, and no command may have run that it did not expect. On Folia, this is how a call on the wrong thread shows. The proxy part prints a warning whenever it refuses or drops something. `USUAL` lists what a healthy server prints as well.

## With other plugins

Use the script itself to put more on the servers. Build what it needs once:

```sh
./gradlew :prompt-paper:shadowJar :prompt-paper:probeJar
```

```sh
PAPER_SMOKE_EULA=true python3 scripts/network_smoke.py \
  --plugin prompt-paper/build/libs/CommandPrompter-<version>.jar --logs /tmp/network-logs \
  --add-plugin /path/to/Other.jar --add-files /path/to/files --allow '\[Other\]' \
  velocity 26.3 paper menus
```

- `--add-plugin` copies a JAR into the `plugins` folder of every server. Repeat it for more.
- `--add-files` copies the contents of a folder into every server's directory, over what is there, such as `plugins/Other/config.yml`.
- `--allow` is a regular expression for messages of other plugins that are no reason to fail.
- `--times` prints how long each part takes.

The simulated players speak only the version of the server.

## The servers

| Server | Builds |
| --- | --- |
| Paper | The ones of the [Paper test](paper-smoke.md) |
| Folia | 26.1.2 build 8, 26.3 build 31. There is no stable build for the other versions. |
| Proxies | The ones of the [proxy test](proxy-smoke.md) |

The files are kept in the same folders as those of the other two tests, below `$GRADLE_USER_HOME/caches/commandprompter`, and checked by SHA-256. To update a build, change it in `SOFTWARE` in `scripts/network_smoke.py`. A unit test compares the Paper builds with `smokeBuilds` in `prompt-paper/build.gradle.kts`.

The numbers of the packets differ between versions. The script does not list them, but lets the data generator inside each server write them down once. If a new Minecraft version changes what is in a packet, look at `Player.see` and the methods below it.

## Isolation and diagnostics

Everything listens on `127.0.0.1` only. Servers and proxies run in offline mode, with statistics and update checks off. Each network has a temporary directory that is removed afterwards. The script stops only what it started, also after a failure, Ctrl+C, a closed terminal or a cancelled CI job. `kill -9` on the script leaves its servers behind.

A server has 120 seconds to start, anything else 20 seconds, and the whole run 15 minutes (`--limit`). The script waits for conditions instead of fixed times wherever it can.

A failure names the network, the part and the check, followed by the end of each console:

```text
velocity on Minecraft 26.3, folia
  following: check "takes the player along and runs the command there": no 'visit Bob' by Alice on factions within 20 s
```

Find the full consoles in `prompt-paper/build/reports/network-smoke/<proxy>-<server>-<version>/`. A network ends at the first check that fails. The others still run.

## Changing the checks

A part puts its own players in place with `network.cast(…)`, so it can run alone. `@checks(8)` above it is the number of `network.check(…)` blocks. If one is skipped, the numbers differ and the run fails.

Behind Velocity, `lobby` has the forwarding secret in its configuration, and `factions` in `PAPER_VELOCITY_SECRET`.

The servers also have a small plugin of our own, `SmokeProbe` in `prompt-paper/src/probe`. It tells the script what a menu contains, which commands ran, for whom and on which thread, and what the API answers. It can also slow a server down. It uses only what every other plugin can use too. On Folia it lets players join far away from each other, so that each has a thread of their own.

When you add a check, break the Java code on purpose and see that the check fails.

## CI and offline tests

The **Java CI** workflow has a `network-smoke` job. Like the Paper job, it runs only if the repository variable `PAPER_SMOKE_EULA` is `true`. A failed job uploads the consoles as `network-consoles`.

The build job tests the script itself, without Java, a server or a download:

```sh
python3 -B -m unittest discover -s scripts -p 'test_network_smoke.py'
```
