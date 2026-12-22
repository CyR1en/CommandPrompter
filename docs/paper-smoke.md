# Live Paper smoke tests

The smoke test installs the packaged CommandPrompterPaper JAR in a fresh server directory. It checks the Paper build, loopback binding, plugin enable message and server readiness. It then runs `commandprompter version`, `commandprompter reload`, and `commandprompter version` again from the console. Both version replies must match the version in the JAR's `paper-plugin.yml`. A pass also requires plugin disable and a clean process exit after `stop`.

## Run locally

Use JDK 25 and Python 3.9 or newer on a machine that can download Paper and the vanilla server. Only run a live test if you have accepted the [Minecraft EULA](https://aka.ms/MinecraftEULA) and are authorized to run a server in this environment. The opt-in applies to that invocation. Neither `build` nor `check` starts a server.

Run all four builds in order from the repository root.

```sh
PAPER_SMOKE_EULA=true ./gradlew :prompt-paper:paperSmoke
```

To run a single line, add `-PpaperVersion=26.2`. The default task builds the shadow JAR. To test an existing package, supply a path relative to the repository root or an absolute path.

```sh
PAPER_SMOKE_EULA=true ./gradlew :prompt-paper:paperSmoke \
  -PpaperVersion=26.3 -PpaperSmokePlugin=/path/to/CommandPrompterPaper.jar
```

The task verifies cached Paper JARs by SHA-256 and downloads missing or damaged ones. They live under `$GRADLE_USER_HOME/caches/commandprompter/paper-smoke` (normally `~/.gradle/caches/commandprompter/paper-smoke`), alongside a separate Paperclip cache for each build. Paperclip fetches the vanilla server on first boot. Run one invocation at a time per cache.

| Supported line | Minecraft | Paper build and metadata | Channel |
| --- | --- | --- | --- |
| 26.1.x | 26.1.2 | [74](https://fill.papermc.io/v3/projects/paper/versions/26.1.2/builds/74) | Stable |
| 26.2 | 26.2 | [92](https://fill.papermc.io/v3/projects/paper/versions/26.2/builds/92) | Stable |
| 26.3 | 26.3 | [134](https://fill.papermc.io/v3/projects/paper/versions/26.3/builds/134) | Beta |
| 26.4.x | 26.4.1 | [81](https://fill.papermc.io/v3/projects/paper/versions/26.4.1/builds/81) | Alpha |

One module, `prompt-ui-26.1`, holds the server-internals code for all four versions. It is built against the 26.1.2 dev bundle, the same build as the first pin. An anvil prompt whose server code does not fit opens in chat and logs only a debug line, so a boot does not show it. After the boots the task therefore compiles the module against each selected server and fails if the classes differ. That version then needs a module of its own. Beta and alpha builds can still change what the module relies on. When updating a pin, check the corresponding [Paper build metadata](https://docs.papermc.io/misc/downloads-service/), update the build number and `server:default` SHA-256 in `prompt-paper/build.gradle.kts`, and run the new pin. Keep this table and the workflow matrix in sync.

## Isolation and diagnostics

Every JVM binds to `127.0.0.1` on an OS-assigned port. Query, RCON, server management and status are disabled. The runner caps the heap at 1 GiB and the JVM processor count at two. Each temporary directory contains its own EULA file, properties, plugin config and world. It is removed after exit, including after a failed assertion. The runner never touches the persistent `testserver` directory.

Startup has a shared 240-second deadline, each command has 30 seconds, and shutdown has 60 seconds. On failure the runner requests `stop`, then escalates to termination and forced exit for its own child process only. It prints the failed stage and the last 80 console lines. Find full logs in `prompt-paper/build/reports/paper-smoke/paper-<version>-<build>.log`.

## CI and offline tests

The **Java CI** workflow runs the offline harness tests on normal builds. Run them locally without Java, server downloads or EULA opt-in.

```sh
python3 -B -m unittest discover -s scripts -p 'test_paper_smoke.py'
```

Live CI is off by default. A repository administrator who has accepted the EULA for the CI environment can set the Actions repository variable `PAPER_SMOKE_EULA` to `true`. The workflow then runs a separate job for each pin against the same uploaded build artifact on pull requests to `development` or `release`, pushes to `release`, and manual **Run workflow** invocations. Failed jobs upload their console logs. Remove the variable to disable live CI.

These are console smoke tests. Player interactions, retries, concurrent callbacks and Folia scheduler retirement are covered by the Java regression tests.

## Folia shutdown and live plugin disable

Use `commandprompter reload` for configuration changes and a server restart to replace the plugin. During [normal Folia shutdown](https://docs.papermc.io/folia/reference/overview/#server-shutdown-process), Folia stops region ticks before disabling plugins. Its [entity ownership check](https://github.com/PaperMC/Folia/blob/4e39ccda910bb159c647468e9c05276eb69f9c0e/folia-server/paper-patches/features/0001-Region-Threading-Base.patch#L158-L190) recognizes the shutdown thread. CommandPrompter closes owned screens inline while inventory listeners are still registered.

**Avoid hot-unloading CommandPrompter with players online.** Disabling only the plugin while regions continue ticking can leave an open picker without its click guard. Once the plugin is disabled, the entity scheduler can reject new tasks. Cleanup then discards the prompt state, but cannot guarantee closing an inventory owned by another region. Closing a custom screen provider while CommandPrompter stays enabled can still use the player's scheduler.
