# Proxy smoke tests

The smoke test puts the packaged CommandPrompter JAR on real Velocity and BungeeCord proxies. It checks the main rules of the proxy part from the outside: which players and servers a menu lists, which commands run where, what a server may not do, approvals, `-follow`, shared presets, the settings and `/cmdpproxy`. The players and the Paper servers are simulated, so it says nothing about what a menu looks like in game. Rules that need a clock the test controls, such as how long filter answers are reused and when a `-follow` expires, belong in the Java tests.

## Run locally

Use JDK 25 and Python 3.11 or newer. Neither proxy has an EULA, so there is nothing to accept and no switch to set. `build` and `check` do not start a proxy.

```sh
./gradlew :prompt-proxy:proxySmoke
```

This builds the shadow JAR and runs five cases on both proxies and four Minecraft versions, so 40 proxies in total. It takes about half a minute on 8 or more cores and about 100 seconds with two at once. To test an existing package, supply a path relative to the repository root or an absolute path.

```sh
./gradlew :prompt-proxy:proxySmoke -PproxySmokePlugin=/path/to/CommandPrompter.jar
```

While you work on one thing, run the script itself and name what to run. All words have to match.

```sh
./gradlew :prompt-paper:shadowJar :prompt-proxy:probeJar
python3 scripts/proxy_smoke.py --plugin prompt-paper/build/libs/CommandPrompter-<version>.jar \
  --probe prompt-proxy/build/proxy-smoke/PermissionProbe.jar \
  --logs /tmp/proxy-logs --cache ~/.gradle/caches/commandprompter/proxy-smoke velocity 26.4.1 approvals
```

| Case | What it checks |
| --- | --- |
| `commands` | Pickers, clicks, vanished players, prompts in proxy commands, forged messages and `-follow` |
| `filters` | Filters by server and by player, full pages, restricted and hidden servers, permissions, and what other plugins on the proxy may cancel, pass on, change, deny or redirect |
| `actions` | Post-commands with `run_on`, a new or broken `presets.json`, and how long a server may keep a player who is about to leave it |
| `approvals` | Questions to a player on another server, while people move, leave or do not answer |
| `owner` | Every state in `/cmdpproxy status`, the settings, a broken `config.yml`, hints about mistakes, a server that is added while the proxy runs, and servers that are not linked |

## The proxies

| Proxy | Build | Minecraft versions |
| --- | --- | --- |
| Velocity | [4.4.1, build 1](https://fill.papermc.io/v3/projects/velocity/versions/4.4.1/builds/1) | 26.1.2, 26.2, 26.3, 26.4.1 |
| BungeeCord | [2122](https://github.com/SpigotMC/BungeeCord/releases/tag/build/b2122) | 26.1.2, 26.2, 26.3, 26.4.1 |

These are the oldest supported builds. The script verifies the cached JARs by SHA-256 and downloads missing or damaged ones to `$GRADLE_USER_HOME/caches/commandprompter/proxy-smoke` (normally below `~/.gradle`). With `--offline` it never downloads. To update a pin, change the file name, the URL and the SHA-256 in `PROXIES` at the top of `scripts/proxy_smoke.py`. A download is tried three times. A new Minecraft version needs a row in `MINECRAFT`. If its packets changed, look at `join_game` and `Server.login` too.

On BungeeCord, `config.yml` says who has which permission. Velocity has nothing like it, so the cases that need permissions also load `PermissionProbe`, a small plugin of our own in `prompt-proxy/src/probe`. `bungee_rights` and `velocity_rights` in `CASES` give the same rights on both. In `filters`, the plugin also does what `others` says other plugins do. On BungeeCord, the same JAR does that too, and replaces `/server` with one that needs the permission `probe.server`, as a plugin with its own `/server` might.

## Isolation and diagnostics

Everything listens on `127.0.0.1` only, and both proxies run in offline mode with their statistics off. Each proxy gets a temporary directory that is removed afterwards, a heap of 256 MiB and two processors. The script starts as many proxies at once as there are processors, but at least two and at most eight (`--at-once`).

A proxy has 90 seconds to start, anything else that has to happen 20 seconds, and the whole run 10 minutes (`--limit`). The script waits for conditions, so a slow machine only makes it slower. It sleeps where time itself is the point, and for 0.3 seconds where nothing may happen.

A failed check, Ctrl+C, a closed terminal and a cancelled CI job all stop the proxies. `kill -9` on the script cannot, and leaves the ones that were running behind.

A failure names the proxy, the Minecraft version, the case and the check, followed by the last 30 console lines:

```text
velocity on Minecraft 26.2, commands
  check "a vanished player is not listed, counted, picked or followed": expected (['Bob'], 1), got (['Bob', 'Cleo'], 2)
```

Find the full consoles in `prompt-proxy/build/reports/proxy-smoke/<proxy>-<minecraft>-<case>.log`. The other cases still run. Within a case, the checks build on each other, so it ends at the first one that fails.

## Changing the checks

The message format in the script is written from its description, not from the Java code. Keep it that way: if both sides used the same code, a mistake in it would go unnoticed. When the format changes on purpose, change `prompt-network` and the script separately.

A case consists of parts that run one after the other on the same proxy. `@checks(8)` above a part is the number of `proxy.check(…)` blocks it runs. If a check is skipped, the numbers differ and the run fails. When you add a check, raise the number, then break the Java code on purpose and see that the check fails.

## CI and offline tests

The **Java CI** workflow runs the proxy test for every pull request to `development` or `release`, also from forks, against the JAR that its build job uploaded. A failed job uploads the consoles as `proxy-consoles`.

The build job also tests the script itself, without Java, a proxy or a download:

```sh
python3 -B -m unittest discover -s scripts -p 'test_proxy_smoke.py'
```
