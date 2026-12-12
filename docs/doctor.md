# CommandPrompter doctor

Run `/cmdp doctor` or `/commandprompter doctor` in game. From the server console, omit the leading slash. The command and its help entry require `promptpaper.doctor`, which defaults to operators and is included in `promptpaper.admin`.

Doctor checks the **active configuration**. It does not read edits waiting on disk, reload the plugin, open screens, run commands, evaluate scripts, or contact external services. A failed reload can leave an earlier configuration active. Consult the reload error when diagnosing a rejected edit.

## Reading the report

| Check | What to look for |
| --- | --- |
| Versions and UI | Compare the running Minecraft version and server build with the selected UI provider’s target. A target can cover multiple patch versions. If no provider matched, check that the installed plugin supports this server version. |
| Hooks | Only active built-in integrations appear. PlaceholderAPI readiness means an expansion provider is registered. Doctor never expands a placeholder for a player. An inactive optional integration is normal. |
| Bedrock forms | Disabled means `Geyser-Anvil-Forms` is off. Ready means it is on and a form provider is registered. Fallback means it is on with no provider. Check Geyser or Floodgate if you want native forms. No individual player connection is tested. |
| Activity | Active prompt sessions and pending approval requests are separate counts. Reservations for later approval gates do not count as pending requests. Counts can change while you read them. |
| Presets | Counts cover prompts, post-commands, approval gates and conditional post-commands. Remove whitespace from prompt and post-command IDs so they can be referenced. |
| Validators | Each nonblank alias with a regex, JavaScript expression or enabled online-player check counts once. Check `Input-Validation` in `prompt-config.yml` for missing aliases or rules. Doctor checks whether each rule is configured and leaves script execution to runtime. |
| References | Compare the validator aliases in `presets.json` with `Input-Validation` and catalog item categories with `item-catalogs.yml`. Counts are per reference. Doctor cannot check references that only appear in commands, external menus or player input. |

The configuration check also flags deprecated or conflicting syntax settings, out-of-range numbers adjusted at load time and invalid item model keys. Check the startup or reload warnings for the exact settings. A passing result applies only to the checks above. A question mark or JSON `null` means the value is unavailable. If the configuration check is incomplete, retry when startup or reload has finished and check that the registries loaded.

## Exporting a report

Run `/cmdp doctor export` or `/commandprompter doctor export`. The command shows the report and saves the same snapshot as a new UTF-8 JSON file named `doctor-<timestamp>.json` in the plugin data folder, normally `plugins/CommandPrompterPaper/`. The write runs asynchronously. Wait for the filename before copying the file. For RCON, the final save result goes to the server console.

The command accepts no path or URL. It skips a symlinked data folder and never overwrites an existing file. If saving fails, check the data folder and its write permissions. Remove old reports when you no longer need them.

The export includes version numbers, the selected UI target, built-in integration names, status values and counts. It excludes player details, UUIDs, answers, commands, approval tokens, configuration text, preset IDs, validator aliases, filesystem paths, error messages and custom translations. Nothing is uploaded. Review the version and integration details before sharing the file.
