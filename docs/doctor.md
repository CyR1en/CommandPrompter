# CommandPrompter doctor

Run `/cmdp doctor` or `/commandprompter doctor` in game. From the server console, omit the leading slash. The command and its help entry require `promptpaper.doctor`, which defaults to operators and is included in `promptpaper.admin`.

Doctor checks the **active configuration**. It does not read edits waiting on disk, reload the plugin, open screens, run commands, evaluate scripts, or contact external services. A failed reload can leave an earlier configuration active. Consult the reload error when diagnosing a rejected edit.

## Reading the report

| Check | What to look for |
| --- | --- |
| Versions and UI | Compare the running Minecraft version and server build with the selected UI provider’s target. A target can cover multiple patch versions. If no provider matched, check that the installed plugin supports this server version. |
| Hooks | Only active built-in integrations appear. PlaceholderAPI readiness means an expansion provider is registered. Doctor never expands a placeholder for a player. An inactive optional integration is normal. |
| Bedrock forms | Disabled means `Geyser-Anvil-Forms` is off. Ready means it is on and a form provider is registered. Fallback means it is on with no provider. Check Geyser or Floodgate if you want native forms. No individual player connection is tested. |
| Activity | Active prompt sessions and pending approval requests are separate counts. Pending requests include those to and from players on [other servers](network.md#ask-someone-on-another-server-for-approval). Reservations for later approval gates do not count. Counts can change while you read them. |
| Network | How this server stands with the proxy. See [the states](#network) below. |
| Presets | Counts cover prompts, post-commands, approval gates and conditional post-commands. Remove whitespace from prompt and post-command IDs so they can be referenced. |
| Shared presets | Appears only when the proxy shares a `presets.json`. The counts above then include its presets. If this server's own `presets.json` has other presets with the same IDs, those are used instead, and doctor says how many. The server console names them when the server starts, and again when that changes. If the current file has not arrived yet, an older copy may still be in use. It travels over a player's connection, so have a player join. If the file has a mistake, the last copy that worked stays in use and the server console names the mistake. A server with its own `Syntax.Template` in `config.yml` does not use shared presets. |
| Validators | Each nonblank alias with a regex, JavaScript expression or enabled online-player check counts once. Check `Input-Validation` in `prompt-config.yml` for missing aliases or rules. `Online-Player` counts as enabled when it is `true` or `network`. Doctor checks whether each rule is configured and leaves script execution to runtime. It does not report a missing JavaScript engine. Look for that warning at startup. The comments above `Input-Validation` in `prompt-config.yml` say what to do about it. |
| References | Compare the validator aliases in `presets.json` with `Input-Validation` and catalog item categories with `item-catalogs.yml`. Counts are per reference. Doctor cannot check references that only appear in commands, external menus or player input. |

The configuration check also flags deprecated or conflicting syntax settings, out-of-range numbers adjusted at load time and invalid item model keys. Check the startup or reload warnings for the exact settings. A passing result applies only to the checks above. A question mark or JSON `null` means the value is unavailable. If the configuration check is incomplete, retry when startup or reload has finished and check that the registries loaded.

## Network

Prompts reach other servers when this plugin also runs on the Velocity or BungeeCord proxy. `/cmdpproxy status` on the proxy shows the same states for every server. [Prompts across servers](network.md) explains the setup.

| State | What to do |
| --- | --- |
| Linked | Nothing. |
| No answer from a proxy | Without a proxy, nothing. Otherwise install the same jar on the proxy and restart it. |
| Wrong or missing key | Copy `network.key` from the plugin's folder on the proxy to `plugins/CommandPrompterPaper/` and run `/cmdp reload`. With Velocity's modern forwarding there is no such file. The key then comes from the forwarding secret, so it has to be the same on both sides, and neither the proxy nor this server may have a `network.key`. Delete it and restart that side. |
| Different version | Update the older side. |
| Player forwarding is off, so UUIDs differ | Turn on forwarding on the proxy and on this server. |
| Switched off | Set `Network.Enabled` to `true` in `config.yml` and run `/cmdp reload`. |
| Nobody is online, cannot check | Messages travel over players' connections, so one player has to be here. |

If players' connections differ, doctor shows the best one.

## Exporting a report

Run `/cmdp doctor export` or `/commandprompter doctor export`. The command shows the report and saves the same snapshot as a new UTF-8 JSON file named `doctor-<timestamp>.json` in the plugin data folder, normally `plugins/CommandPrompterPaper/`. The write runs asynchronously. Wait for the filename before copying the file. For RCON, the final save result goes to the server console.

The command accepts no path or URL and never overwrites an existing file. If two exports share a millisecond or a filename is already taken, doctor tries numeric suffixes from `-1` through `-31` before `.json`. If all 32 names are taken, retry the export. For persistent failures, check the data folder and its write permissions. Remove old reports when you no longer need them.

Keep the server’s plugins directory writable only by trusted accounts. Doctor rejects a symlinked data folder. On filesystems with Java `SecureDirectoryStream` support, it opens the data folder relative to the plugins directory without following links. Every attempt uses that same open folder, even if the directory is renamed. Doctor checks the configured location again before confirming a save. If the folder moved during export, the report may exist in the original directory even though the command reports a failure.

On other filesystems, doctor checks the folder without following links before and after creating the file and compares directory identities when available. If it detects a change before writing, an empty file may remain. These checks cannot prevent every concurrent directory replacement. Use the on-screen report if untrusted accounts can change the folder during export.

The export includes version numbers, the selected UI target, built-in integration names, status values and counts. It excludes player details, UUIDs, answers, commands, approval tokens, configuration text, preset IDs, validator aliases, filesystem paths, error messages and custom translations. Nothing is uploaded. Review the version and integration details before sharing the file.
