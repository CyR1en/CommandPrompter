# CommandPrompter Studio

Use [Studio](https://cmdp.cyr1en.dev) to edit configuration files in your browser or [pair with the server](#pair-and-publish) to publish presets. Pairing gives Studio access to `presets.json` only. It never reads or writes the server's YAML files.

Behind a proxy, Studio edits the presets of the paired server only. It does not show or change [presets that the proxy shares](network.md#share-presets).

## Install configuration files

1. Back up `config.yml` and `prompt-config.yml` from `plugins/CommandPrompterPaper/`. In **Configuration** (**Config** on phones), choose **Import** and select your current files. Starting from the defaults would replace your existing settings.
2. Edit general settings such as timeouts, permissions and syntax in `config.yml`. Use `prompt-config.yml` for screens, validators and custom mappings. Press **/** to search both files, or switch to **YAML** to edit the current section directly.
3. Choose **Export** and review any reported issues. Download one file or choose **Both files** and extract `commandprompter-config.zip`. Review the changes against your backups, especially permissions and input validators.
4. Copy the edited YAML files into `plugins/CommandPrompterPaper/`. Save any open server preset draft before running `cmdp reload` in the console. Reloading disconnects Studio even if validation fails. A successful reload also ends active prompts.
5. Check the console for warnings and try a prompt that uses the changed settings. To undo the changes, restore the backed-up files and run `cmdp reload` again.

## Pair and publish

Use a CommandPrompter build that includes `cmdp studio`. Replace the plugin JAR with the server stopped, then start it normally. Pairing requires console access and an outbound secure WebSocket connection to [cmdp.cyr1en.dev](https://cmdp.cyr1en.dev) on port 443. You can leave RCON disabled without opening any new inbound ports.

1. In the server console, run `cmdp studio`. Open the link within two minutes, or paste it into **Connect server** in an existing Studio tab.
2. Confirm the hostname. Run the `cmdp studio approve` command shown in **your own tab** in the same console. One wrong code invalidates the invitation. Anyone you approve can read the entire preset file and edit prompts.
3. Studio opens a separate working copy of `presets.json`. Check that the eight-character server ID matches the console. The ID changes when the plugin restarts. Under **Import**, choose **Selected preset** or **Local library** to bring in your saved work. Merging updates matching IDs and keeps other presets. Your local workspace stays separate.
4. Choose **Publish**, review the differences, then choose **Publish changes**. The plugin checks the file revision and runs its preset parser with the server's current template syntax. It saves the previous bytes as `presets.before-studio.json`, replaces the file atomically and publishes the new registry snapshot. New prompts pick up the edits without a full reload.
5. Changes to post-commands, conditional commands or approval gates need a second check. Read the command, its execution identity and any argument substitutions. Compare the revision shown in Studio with the one in the console. Only then run the one-time `cmdp studio apply` command. The request expires in two minutes. **Cancel request** leaves the file alone.

Pairing always opens the server's own `presets.json`, never the one that a proxy shares with the network. A server refuses its own file if a command in it has `run_on`, so Studio marks such commands before you publish. To edit the network's file, choose **Import** while Studio is not paired. **Export** it, copy it into the plugin folder of the proxy as `presets.json` and run `cmdpproxy reload` there. The **Run on** setting appears on every action as soon as one command in the file has `run_on`. Add the first one in the **JSON** tab.

If another editor, `cmdp preset` or a direct file edit changes the file, Studio offers to compare the server copy with your draft. Choose a version for each conflicting preset and review the combined draft before publishing.

## Stop and recover

- `cmdp studio status` reports the active session. `cmdp studio stop` revokes it. If a publish has entered its final file replacement, the command waits for that replacement to finish. No later write can start from this session. A reload, shutdown or lost connection also ends access. Only one browser can be paired at a time. Sessions expire after 15 minutes of inactivity or one hour total.
- A disconnected draft stays in its original tab. Reconnect with a fresh link or export it before closing the tab. If a connection breaks while publishing, compare the server copy before retrying.
- To reverse a publish in the current session, open **Server connection → Restore previous draft**. Review and publish it. For recovery from disk, disconnect first, back up the current file, copy `plugins/CommandPrompterPaper/presets.before-studio.json` over `presets.json` and run `cmdp reload`. A full reload ends active prompts. Each Studio publish replaces this one backup.
- Studio accepts regular UTF-8 JSON files up to 1 MiB, with at most 256 entries per category. Resolve duplicate keys, comments, unsupported fields and symbolic links on disk before editing. Server-side validation can reject a draft that the browser accepts.

## Trust and hosting

The plugin starts no Studio network connection until the console requests one. Players, command blocks and RCON senders cannot pair, even with administrator permissions. Treat the console, other plugins that can dispatch as that console, the browser and the host serving Studio's JavaScript as trusted. Never approve a code or command sent by someone else. A prompt change can affect validation and existing privileged flows.

The invitation contains a fingerprint of an ephemeral public key. The plugin and browser establish per-session encryption keys. The relay forwards encrypted files and messages in memory and can observe connection metadata, timing and sizes. It cannot approve a session. Studio offers no endpoint for executing commands, listing files or accessing other plugins. Commands inside published presets remain subject to the plugin's normal execution rules.

To use your own [Studio deployment](https://github.com/CyR1en/CommandPrompter-Studio), set the JVM property `-Dcommandprompter.studio.origin=https://studio.example.com` before `-jar`. Set the relay's `STUDIO_ORIGINS` to that exact origin without a trailing slash. Proxy both HTTPS and WebSocket upgrades. Plain HTTP is accepted only for local testing on a loopback origin.
