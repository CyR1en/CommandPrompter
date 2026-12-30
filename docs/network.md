# Prompts across servers

Put CommandPrompter on your Velocity or BungeeCord proxy as well as on your Paper servers, and prompts work across all of them. Players can pick someone on another server, choose a server from a menu, and use prompts in commands of the proxy such as `/server` and `/send`.

Servers without a proxy need nothing from this page.

- [Set it up](#set-it-up)
- [Check that it works](#check-that-it-works)
- [Use it](#use-it): [players](#pick-a-player-on-another-server), [proxy commands](#prompts-in-proxy-commands), [servers](#pick-a-server), [`-follow`](#go-there-first), [approvals](#ask-someone-on-another-server-for-approval), [the picked player](#use-what-was-picked), [typed names](#check-a-typed-name)
- [Share presets](#share-presets) and [run a command somewhere else](#run-a-command-somewhere-else)
- [Settings](#settings) and [permissions](#permissions)
- [When something does not work](#when-something-does-not-work)
- [Security](#security)

## Set it up

You need Velocity 4.4.1 or BungeeCord build 2122, or newer, and servers with Paper or Folia 26.1.2 or newer. BungeeCord can run on Java 17 or newer, while Velocity itself needs Java 25. The proxy and every server get the same file, version 3.5.0 or newer.

### 1. Turn on player forwarding

Without it, your servers know players by other UUIDs than the proxy does, and CommandPrompter does not link them. If your network already has it, go on with step 2.

| Proxy | On the proxy | On every server |
| --- | --- | --- |
| Velocity | `player-info-forwarding-mode = "modern"` in `velocity.toml` | `online-mode=false` in `server.properties`. In `config/paper-global.yml`, under `proxies.velocity`, set `enabled` to `true`, `secret` to the text in the proxy's `forwarding.secret`, and `online-mode` to the same value as in `velocity.toml`. |
| BungeeCord | `ip_forward: true` in `config.yml` | `online-mode=false` in `server.properties`. With Paper 26.4 or newer, also set `enabled` to `true` in `config/paper-global.yml`, under `proxies.bungee-cord`. With an older version, set `bungeecord` to `true` in `spigot.yml`, under `settings`. |

Restart the proxy and the servers afterwards. PaperMC explains [forwarding](https://docs.papermc.io/velocity/player-information-forwarding/) and [how to keep players from connecting to a server directly](https://docs.papermc.io/velocity/security/).

### 2. Install the file

1. Stop the proxy and the servers.
2. **If you update from 3.4.0 or older**, delete `CommandPrompterPaper-<old version>.jar` from `plugins` on every server. The file has a new name, so the new one does not replace it. With both, Paper logs `Ambiguous plugin name` and may load the old one. Keep the folder `plugins/CommandPrompterPaper`, which has your settings.
3. Put `CommandPrompter-<version>.jar` into `plugins` on the proxy and on every server.
4. Start the proxy, then the servers.

### 3. Copy the key

**With Velocity's `modern` forwarding there is nothing to copy.** The proxy and the servers use the forwarding secret they already share, also if you set it with the variables `VELOCITY_FORWARDING_SECRET` and `PAPER_VELOCITY_SECRET`. If the proxy wrote a `network.key` before you turned on `modern`, delete that file on the proxy and on every server, and restart them. It counts before the secret.

With BungeeCord, or with another forwarding mode on Velocity, the proxy writes a file named `network.key` when it starts. Its console says where:

| Proxy | Folder of the plugin on the proxy |
| --- | --- |
| Velocity | `plugins/commandprompter/` |
| BungeeCord | `plugins/CommandPrompter/` |

Copy the file to `plugins/CommandPrompterPaper/` on every server and run `/cmdp reload` there. Keep it secret, like a password.

### If you have several proxies

Install the file on each of them. A menu lists the players and servers of the proxy that the player is connected to, not those of the other proxies. If some servers are behind more than one proxy, these proxies need

- the same key: copy `network.key` from the first proxy to the others too, and restart them. With `modern` forwarding, they need the same forwarding secret.
- the same [`presets.json`](#share-presets), because a server uses the file of the proxy it heard from last. If they differ, the shared presets change with whoever joins, and the console of the server says so.

## Check that it works

The proxy and a server talk over the connections of players, so **at least one player has to be on a server** before you can see anything. A new server with Paper 26.3 or newer has its whitelist on, so run `whitelist add <name>` in its console before you join. Join a server, then run `cmdpproxy status` in the console of the proxy:

```text
creative: nobody there, cannot check
lobby: linked
survival: wrong or missing key
```

`/cmdp doctor` on a server shows the same from its side.

| Status | What to do |
| --- | --- |
| `linked` | Nothing. If a reason follows, the server is linked but cannot use everything: see [shared presets](#share-presets), or the reason itself. |
| `no answer (plugin missing?)` | Install the file on that server and look for errors when it starts. Right after a player joined, wait a few seconds and ask again. |
| `wrong or missing key` | Copy `network.key` again and run `/cmdp reload` there. With Velocity's `modern` forwarding, the secret has to be the same on both sides, and neither the proxy nor the server may have a `network.key`. Delete it and restart that side. |
| `different version` | Update the older side. |
| `player forwarding is off, so UUIDs differ` | Go back to [step 1](#1-turn-on-player-forwarding). |
| `switched off in its config.yml` | Set `Network.Enabled` to `true` in the server's `config.yml` and run `/cmdp reload` there. |
| `nobody there, cannot check` | Join that server and ask again. |

Then try it in the game. This opens a menu with your servers and takes you to the one you click:

```text
/server <srv:Where to?>
```

You need the permission `promptpaper.use` on the server you are on, as for every prompt.

## Use it

### Pick a player on another server

In a command of the proxy, `<p:Who?>` lists the players of all servers. In a command of a server it lists that server, as before. Add the filter `n` to list the whole network there.

| Command | Lists |
| --- | --- |
| `/send <p:Who?> lobby` | Everyone, because `/send` belongs to the proxy |
| `/mail <p:n:Who?>` | Everyone |
| `/mail <p:ns:Who?>` | Everyone but yourself |
| `/mail <p:srvsurvival;:Who?>` | Players on `survival` |
| `/mail <p:srvsurvival,creative;:Who?>` | Players on either of them |
| `/send <p:srv;:Who?> lobby` | Only players on your own server |

The server is shown below each head, and the search finds names of players and of servers. A click is checked once more. If the player has left meanwhile, nothing runs and the list is updated.

A name in `srv…;` is a server as the proxy calls it, or a [group](#on-the-proxy) of servers. Do not forget the `;` at its end.

These filters say who is listed. Put them together as you like: `nlpgvip;s` is everyone on the network in the group `vip`, without you.

| Filter | Lists | On other servers |
| --- | --- | --- |
| `s` | Everyone but you | Yes |
| `perm<node>;` | Players with a permission, such as `permduels.join;` | Yes, but not in a tag that a player types |
| `lpg<group>;`, `lpo` | LuckPerms: players whose main group is this one, or the same as yours | Yes |
| `tt`, `tn` | Towny: your town or nation | Yes |
| `ht` | HuskTowns: your town | Yes |
| `wgrm<region>;`, `wgro<region>;` | WorldGuard: members or owners of a region | Yes |
| `w`, `r<blocks>`, `wgr` | Your world, players near you, your WorldGuard region | No. They cannot be combined with `n` or a server. |

- Each server checks its own players. A server without the plugin that a filter needs lists nobody.
- Players cannot use `perm` in a tag they type, because it would tell them who has which permission. Use it in a preset. Operators usually have every permission, so they are listed too.
- A filter only decides what the menu shows. Players can still type any name by hand, so the command itself has to check who may be its target.

This preset lists the players on `pvp` who have the permission `duels.join`, without yourself. Put it into the list `prompts` in `presets.json` and use it as `/duel <@duel_target>`:

```json
{
  "type": "player_ui",
  "id": "duel_target",
  "prompt_text": "Who do you want to duel?",
  "filter": "srvpvp;permduels.join;s"
}
```

Without the proxy, `n` lists the players of the server you are on, so the same preset works everywhere. A filter that names a server then shows a message instead of a menu.

### Prompts in proxy commands

Write tags in a command of the proxy as in any other. The player answers them on the server they are on. The finished command then runs on the proxy, with the permissions they have there. An operator of a server is nobody special on the proxy: for `/send`, players need `velocity.command.send` or `bungeecord.command.send` there.

```text
/send <p:Who?> <srv:Where to?>
```

There is no list of commands to keep. The server's `Ignored-Commands` count here as well. Its `Allowed-Commands-In-Prompt` do not: the server never sees a proxy command without tags, so players can use those while a prompt is open. Other plugins on the proxy, such as a word filter, are asked twice: about what the player typed, with the tags in it, and about the finished command. They can cancel or change both. A spam filter counts both, so set its limits a little higher.

If the finished command has a mistake in it or crashes, it has failed, as on a server: its `on_cancel` commands run, not the `on_complete` ones. BungeeCord never says that a command failed, so there it counts as done.

**Menus are different.** When a menu plugin runs such a command for a player, the proxy only accepts it if its first word is on `menu-commands` in the [settings of the proxy](#on-the-proxy). `server` is on it from the start. Before you add another one, read [what that allows](#security).

`/consoledelegate` and `/playerdelegate` always run the command on the server they were used on.

### Pick a server

```text
/server <srv:Where to?>
```

Each item shows the server's name and how many players you can see there. The one you are on and those that do not answer are marked. The answer is the name of the server. Names, icons, order and who may see a server are set [on the proxy](#on-the-proxy).

As one of the `prompts` in `presets.json`, for `/server <@where>`:

```json
{
  "type": "server_ui",
  "id": "where",
  "prompt_text": "Where to?"
}
```

In a dialog, `<d:server:Where to?>` is a drop-down list of the servers. In a dialog preset, use `"input_type": "server"`. If the name of a server has one of the characters `{}[]<>()$&`, add `-ds` to a dialog tag, or `"sanitize": false` to a preset. They are removed from the answer otherwise.

The server picker does not work without the proxy.

If your `screen-mappings` or another plugin already used `srv` for something else, that one no longer works. Give it another name there and in your commands.

### Go there first

`-follow` moves the player to the server of the player they pick and runs the command there:

```text
/tpa <p:n:Go to who? -follow>
```

In a `player_ui` preset, write `"follow": true`. If both are on the same server already, or there is no proxy, the command runs as usual.

- Only a player prompt can have it, and only one in a command. Do not forget `n` or a server name, or the menu lists only the server you are on.
- Players who type the command need the right to the proxy's own `/server`, which both proxies give to everyone by default. LuckPerms on BungeeCord ignores that default, so give your players `bungeecord.command.server` there. If you took the right away, `-follow` does not get around that. To take everyone along with a command of your servers, add its first word to `menu-commands`.
- It does not work in commands of the proxy, nor with `/consoledelegate` and `/playerdelegate`.
- Commands that run after the main one need a [`run_on`](#run-a-command-somewhere-else), because the player has left by then. Commands for a cancelled prompt (`<!!…>`, `on_cancel`) run if the player could not move. If the proxy says nothing at all, nobody knows whether the player still moves, and neither kind runs.
- If a menu starts the command, its first word has to be on `menu-commands`.
- It does not work together with an item prompt that answers with an inventory slot (`-out:slot`), because that slot holds something else on the other server.
- The command waits half a second after the player arrives, so that other plugins there have loaded them. Change it with `Network.Follow-Delay` on the server they arrive at. If the picked player has left that server or vanished by then, the command does not run, and neither do the ones that would come after it.

### Ask someone on another server for approval

An approval gate asks the player on the server they are on:

```text
/trade <p:n:Trade with?> <!gate:@ask_trade>
```

The gate is one of the `approval_gates` in `presets.json`:

```json
{
  "id": "ask_trade",
  "target": "{0}",
  "message": "{player} wants to trade with you.",
  "timeout": 60
}
```

It looks on this server first. It looks on the others if the player was picked there or if the command belongs to the proxy. For any other target, such as a fixed name, add `"network": true` to the gate.

If the player who is asked changes servers, a gate that looks on the others asks them again there, with the time that is left. For any other gate, that counts as a no. If the one who asks changes servers or leaves, the question is taken back.

A player gets at most six questions from other servers within a minute. After that they count as busy, and the command does not run. The count starts again when they change servers.

### Use what was picked

After a player menu, `{0.uuid}` is the UUID of the player picked in the first prompt and `{0.server}` is the server they were on. `{1.uuid}` belongs to the second prompt, and so on. They work in commands that run afterwards, in conditions, and in the `target` and `message` of a gate:

```text
/rankup <p:n:Who?> <!lp user {0.uuid} promote staff>
```

`{0.server}` has no value when there is no proxy, and the command does not run then. Give it something to use instead: `{0.server:default="here"}`. Neither works for a name that was typed.

### Check a typed name

A validator with `Online-Player: true` accepts players of the whole network in a command of the proxy, and players of this server in any other. With `network` it always accepts the whole network. In `prompt-config.yml`:

```yaml
Input-Validation:
  Anyone-Online:
    Alias: online
    Online-Player: network
    Err-Message: '&cThat player is not online.'
```

```text
/mail <Who? -iv:online>
```

### For plugin authors

Other plugins can list and find players across the network with `CommandPrompterAPI.network()`. See [Players on Other Servers](custom-screens.md#9-players-on-other-servers).

## Share presets

Put a `presets.json` into the plugin's folder on the proxy and every server uses its presets, next to its own. It has the same format. After a change, run `/cmdpproxy reload`. The proxy says what it read, and the servers get the new file at once. A server without players gets it when the next one joins.

- If a server has a preset with the same ID in its own `presets.json`, that one is used there, and the console of the server names it. So move your presets to the proxy. If you only copy a server's file, that server goes on with its own presets.
- If the file has a mistake, the reload says so and the old one stays in use, also after a restart of the proxy. Some mistakes only the servers notice. `/cmdpproxy status` and the consoles then say why, each server goes on with the copy it has, and the commands in it still run on the proxy until a server can use the new file.
- `/cmdp preset` and Studio change the server's own file, never the shared one.
- Every server keeps a copy named `network-presets.json`, so that presets work right after a restart. Do not edit it.
- A server with its own `Syntax.Template` in `config.yml` does not use shared presets, because they are written with the default `{` and `}`.

### Run a command somewhere else

In the shared file, a command that runs after the main one can have a `run_on`:

| `run_on` | Runs |
| --- | --- |
| `"proxy"` | On the proxy, as the console or as the player |
| `"{0.server}"` | On the server where the player picked in the first prompt is now. Always as the console, so it needs `"execute_as": "console"`. |
| none | On the server with the prompt, as before |

This whole `presets.json` tells a warned player why, wherever they are, and then moves them to the lobby:

```json
{
  "prompts": [],
  "post_commands": [
    {
      "id": "warn_reason",
      "command": "minecraft:tell {0} You were warned: {1}",
      "execution_policy": "on_complete",
      "execute_as": "console",
      "allow_args": true,
      "run_on": "{0.server}"
    },
    {
      "id": "warn_move",
      "command": "send {0} lobby",
      "execution_policy": "on_complete",
      "execute_as": "console",
      "delay_ticks": 60,
      "run_on": "proxy"
    }
  ]
}
```

```text
/warn <p:n:Who?> <Reason> <!@warn_reason> <!@warn_move>
```

- As with every preset that runs as the console, the player who uses the command needs `promptpaper.pcm.console`. Operators have it.
- `allow_args` lets an answer have several words. Without it, the command does not run with such an answer.
- An answer can be a word with a special meaning: `send {0} lobby` moves everyone if `{0}` is `all`. Let players pick from a menu there, or check what they type with a [validator](#check-a-typed-name).
- `run_on` also works in both branches of a conditional command and in the `on_deny` of a gate. In a server's own `presets.json` it is an error.
- If such a command cannot run, the console of the server with the prompt, of the proxy or of the other server says why. The main command is not affected. One that you change in the file while a prompt is open does not run after that prompt.
- After a command such as `/server <srv:Where to?>`, the ones without a `run_on` still run on the old server before the player leaves it. On BungeeCord, `/send` with the player's own name is an exception: it moves them at once, so these commands may be lost. One with `delay_ticks` does not keep the player: if they have left by then, it is dropped, together with all that come after it. Give it a `run_on` if it has to run anyway.
- Do not take payment with a `run_on` command. It travels over the connection of the player who used the command, and one for `{0.server}` also over that of the picked player. If that connection breaks at that moment, the command is lost, and the console may say nothing. A player with a modified client can bring this about. That is also true after a command with `-follow`: the other server has to report within 10 seconds that the command worked. After a command of the proxy, even one without a `run_on` is lost if the player quits at the right moment. Only the ones with `"run_on": "proxy"` travel together with such a command, so that either all of them arrive or none.

## Settings

### On the proxy

`config.yml` in the plugin's folder on the proxy. Every line is optional. After a change, run `/cmdpproxy reload`. Prompts that are open can still be finished, but open approval questions are taken back. If the file has a mistake, the reload says so and nothing changes. If the proxy starts with a mistake in it, prompts across servers stay off until you correct it and reload, because the proxy does not know then which servers to hide. If you rename a server, rename it here too, or it is not hidden any more: `/cmdpproxy status` lists the names that the proxy does not know.

```yaml
menu-commands: [server, tpa]
show-unreported-players: false
groups:
  survival: [survival-1, survival-2]
servers:
  survival-1: { name: "<green>Survival 1", icon: GRASS_BLOCK }
  survival-2: { name: "<green>Survival 2", icon: GRASS_BLOCK }
  vip: { permission: network.vip }
  staff: { hidden: true }
```

| Setting | Default | What it does |
| --- | --- | --- |
| `menu-commands` | `[server]` | First words of commands that a menu may start: commands of the proxy, such as `server`, and commands of your servers with `-follow`, such as `tpa`. What players type works without this, but then `-follow` only takes along who may use `/server`. |
| `show-unreported-players` | `false` | Lists players on servers that are not linked. Nobody can tell then whether they are vanished. |
| `groups` | none | Names for several servers, as in `<p:srvsurvival;:Who?>` |
| `servers` | none | How servers look in the server picker, in this order. All others follow by name. |
| `servers.<name>.name` | the server's name | What players see, with colours |
| `servers.<name>.icon` | `ServerUI.Default-Icon` of the server | An item |
| `servers.<name>.permission` | none | Only players with this permission on the proxy know about the server and who is on it |
| `servers.<name>.hidden` | `false` | With `true`, nobody on another server knows about it or who is on it |

Put names that look like numbers in quotes, such as `"1.21"`. On BungeeCord, a `restricted` server is also hidden from players who may not join it.

### On each server

| File | Setting | Default | What it does |
| --- | --- | --- | --- |
| `config.yml` | `Network.Enabled` | `true` | With `false`, the server works on its own |
| `config.yml` | `Network.Follow-Delay` | `10` | Ticks that a command with `-follow` waits after the player arrives here (0 to 100) |
| `prompt-config.yml` | `PlayerUI.Server-Line` | `&8%server%` | The line below a head in a list with players of other servers. Empty hides it. |
| `prompt-config.yml` | `ServerUI.Default-Icon` | `Compass` | The icon of servers that have none on the proxy |
| `prompt-config.yml` | `ServerUI.Players-Line` | `&7%players% online` | Below a server that answers |
| `prompt-config.yml` | `ServerUI.Here-Line` | `&aYou are here` | Below the server you are on |
| `prompt-config.yml` | `ServerUI.Offline-Line` | `&cOffline` | Below a server that does not answer |

The size and the buttons of the server picker are those of `PlayerUI`.

### Permissions

| Permission | Where | Who has it | Allows |
| --- | --- | --- | --- |
| `promptpaper.use` | Server | Operators | Using prompts at all, also in proxy commands. Give it to your players. |
| `promptpaper.inline.network` | Server | Everyone | Listing other servers with a tag the player typed. Without it, such a tag lists only their own server, and one that names a server shows a message instead. Presets do not need it. |
| `promptpaper.pcm.console` | Server | Operators | Using commands with presets that run as the console |
| `promptproxy.admin` | Proxy | Nobody | `/cmdpproxy status` and `/cmdpproxy reload`. The console of the proxy can always use them. |

## When something does not work

First look at `/cmdpproxy status`, which also names what looks like a mistake in `config.yml` and `presets.json`. Then look at the consoles of the proxy and of the server. They say why they refused a command.

| What you see | Why |
| --- | --- |
| The proxy answers a command with a tag in it, for example that the server does not exist | The player's server is not linked, the player does not have `promptpaper.use`, or the command is on `Ignored-Commands`. The consoles say nothing then. |
| "Command failed: this server does not know /send, or did not allow it" on Velocity, or "You do not have permission to execute this command!" on BungeeCord | The player may not use that command on the proxy. For `/send` they need `velocity.command.send` or `bungeecord.command.send`. With LuckPerms on BungeeCord, that also goes for `/server` until your players have `bungeecord.command.server`. |
| "Command failed: this server does not know …", although the main command ran | A command that runs after it belongs to the proxy or to another server. Give it a [`run_on`](#run-a-command-somewhere-else). |
| One server does not use a shared preset, or uses an old one | That server has a preset with the same ID in its own `presets.json`, its `Syntax.Template` is not the default, or its players come from two proxies with different files. Look at its console and at `/cmdp doctor` there. |
| "The proxy refused this command" or "The proxy does not let this command take you to another player" | A menu started the command and its first word is not on `menu-commands`, a player who may not use `/server` typed a command with `-follow`, another plugin on the proxy changed the command to one that the proxy does not have, or one such as CommandWhitelist on Velocity passed it on to the server because it is not on its list. The console of the server says which. |
| A player is missing in the list | They are vanished, their server is not linked, or it is hidden from you. If everyone on a server is missing, look for `Vanish provider failed` in its console: the vanish plugin there is broken, for example because it is too old for your Minecraft version, and then everyone counts as vanished. |
| A clock in the menu | It names the servers that did not answer in time. Their players are missing, or some of them. Without a proxy it only says that some players did not load, which can happen on Folia. |
| "There is no server or group named …" | A typo, or the server is hidden from this player |
| No prompts in proxy commands on one server | Its tags look like ordinary text, for example `_` instead of `<`. The status says so. Choose other characters in `Syntax.Prompt`. |

Nothing waits forever:

| Waiting for | At most | Then |
| --- | --- | --- |
| Another server, for a list or a click | 0.75 seconds | The list opens without that server. After a click, the player is told to try again and the list is updated. |
| The proxy, to open a menu or check a name | 1.5 seconds | The player gets a message. A menu that could not open ends the prompt, and its `on_cancel` commands run. |
| The proxy, to accept a finished command | 3 seconds | The command does not run, not even later. The player is told to try again, and the `on_cancel` commands run. |
| A command on the proxy, to end | 1 second | It counts as done. |
| The proxy, to say how an accepted command went | 5 seconds | The player is told that the command may not have run. No `on_complete` or `on_cancel` commands run. |
| A server, to run the `on_complete` commands before a command of the proxy moves the player | 5 seconds | The player moves. Commands that have not run by then may be lost. |
| A move with `-follow` | About 10 seconds | The command does not run, and the `on_cancel` commands do |
| The proxy, to say what became of a move with `-follow` | 12 seconds | The player is told that the command may not have run. No `on_complete` or `on_cancel` commands run. |
| An answer to an approval | The `timeout` of the gate | It counts as denied |

A player who changes servers while a prompt is open has to start again. There are limits you will hardly meet: a filter that other servers check can have 256 characters, and within a second one player can make the other servers search 50 times and start 50 commands on the proxy or on other servers. Each command with a `run_on` is one of those 50.

## Security

**The key makes a server part of your network.** That is `network.key`, or the forwarding secret with Velocity's `modern` forwarding. Messages are signed with it, so players cannot forge them. Whoever has the key, or controls one of your servers, can

- use every command with a `run_on` in the shared `presets.json`, with any values they like, including those that come from PlaceholderAPI. They cannot change the fixed text. So write what matters into the preset: `lp user {0} parent add vip` is safer than `lp user {0} parent add {1}`.
- run every command on `menu-commands` as any player who is on that server, with the permissions this player has on the proxy, or on another server with `-follow`. Keep that list short. Never put a command on it that can give permissions or run other commands.
- change the answers in a command that a player on that server typed.
- find out which visible players elsewhere have a permission, are in a group or pass any other filter.

They cannot make up other commands for the proxy or another server, and they do not learn who is vanished elsewhere.

If a key got out, stop the proxy, delete `network.key` in the plugin's folder there, start it, and copy the new file to every server. With `modern` forwarding, change the forwarding secret on the proxy and on every server instead, and restart them.

**Hidden players stay hidden.** Vanished players look as if they were offline: they are not listed, counted, found or followed, and nobody on another server can ask them. Only a gate that looks on this server alone still asks them. This works with SuperVanish (the one by MyzelYam), PremiumVanish, VanishNoPacket and EssentialsX, and with every other plugin that sets the metadata `vanished` on whoever it hides, as most do. If yours does not, its players are listed. That is so with the other plugin named SuperVanish, by PhilippCMD on Modrinth. Every server decides about its own players: whoever vanishes and then changes servers is only hidden there if the plugin on that server hides them too.

**A hidden server is not a locked one.** `hidden` and `permission` decide what CommandPrompter shows. They do not keep anyone from joining with `/server`.
