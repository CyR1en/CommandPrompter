![](https://cyr1en.gitbook.io/commandprompter/~gitbook/image?url=https%3A%2F%2F2106637744-files.gitbook.io%2F%7E%2Ffiles%2Fv0%2Fb%2Fgitbook-x-prod.appspot.com%2Fo%2Fspaces%252FDaCb7lTXGFkT8XKPSg62%252Fuploads%252Fwk7HgDvFXOlkedwSBG01%252Fimage.png%3Falt%3Dmedia%26token%3De2e0cdeb-8096-4f8c-b71f-8f24d2e97c79&width=768&dpr=2&quality=100&sign=19482eee&sv=2)  

<p align="center">
  <a href="https://github.com/CyR1en/CommandPrompter/actions/workflows/gradle.yml"><img src="https://img.shields.io/github/actions/workflow/status/cyr1en/commandprompter/gradle.yml?style=for-the-badge&logo=githubactions&logoColor=a6da95"></a>
  <a href="https://cyr1en.gitbook.io/commandprompter/"><img src="https://img.shields.io/badge/GitBook-docs-brightgreen?logo=gitbook&style=for-the-badge&color=7dc4e4"></a>
  <a href="https://modrinth.com/plugin/commandprompter"><img src="https://img.shields.io/modrinth/v/1Ne5mutD?style=for-the-badge&logo=modrinth&logoColor=cad3f5&labelColor=363a4f&color=%23a6da95"></a>
  <a href="./LICENSE"><img src="https://img.shields.io/github/license/cyr1en/CommandPrompter?colorA=363a4f&colorB=91d7e3&style=for-the-badge&logo=data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNTYgMjU2Ij4KPHBhdGggZD0iTTIxNiwzMlYxOTJhOCw4LDAsMCwxLTgsOEg3MmExNiwxNiwwLDAsMC0xNiwxNkgxOTJhOCw4LDAsMCwxLDAsMTZINDhhOCw4LDAsMCwxLTgtOFY1NkEzMiwzMiwwLDAsMSw3MiwyNEgyMDhBOCw4LDAsMCwxLDIxNiwzMloiIHN0eWxlPSJmaWxsOiAjQ0FEM0Y1OyIvPgo8L3N2Zz4=&logoColor=cad3f5"></a>
  <a href="https://discord.com/invite/qHM8kE4XHj"><img src="https://img.shields.io/discord/936346802402238514?style=for-the-badge&color=b7bdf8&labelColor=363a4f&logo=discord&logoColor=cad3f5"></a>
  <a href="https://ko-fi.com/cyr1en"><img src="https://img.shields.io/badge/Kofi-Support_Development-f5a97f?style=for-the-badge&logo=Kofi&logoColor=cad3f5&labelColor=363a4f"></a>
</p>

CommandPrompter turns missing command arguments into prompts on Paper. Players can type an answer, pick a suggestion or fill out a dialog. A menu can start the same flow for whoever clicked its button.

## Try it in game

With the default configuration, grant the player `promptpaper.use` and make sure they can run `/minecraft:tell`. Then try this in game.

```text
/minecraft:tell <d:tab[5]:Recipient> <Message -str>
```

Pick a recipient, then type a message in chat. The command runs after both answers arrive. Type `cancel` in a text prompt to stop. Run `/cmdp` in game or from the console to see the commands you can use. Only players see cancel and approval actions.

The dialog uses **the player's tab completions** for the command so far. Up to five suggestions appear as buttons. Longer lists have pages, a case-insensitive search and a **Use typed value** button. No matches? Edit the filter or submit a value directly. With no suggestions at all, the dialog opens a text field. Only the final selection or typed value counts as an answer.

Omit `[5]` to use `DialogUI.Defaults.Tab.MaxButtons` in `prompt-config.yml`. In a `multi_action` preset, set `actions_source` to `tab_completion` and `max_buttons` to the page size inside `dialog_type`.

## Start a prompt from a menu

Paste one of these blocks into an existing menu item. Both send a private message back to the clicker so you can test without changing inventory or permissions. The menu supplies the player's name and the server console runs `consoledelegate`. Leave off the leading slash.

### DeluxeMenus

Use [DeluxeMenus click actions](https://wiki.helpch.at/helpchat-plugins/deluxemenus/options-and-configurations/actions) with the [PlaceholderAPI Player expansion](https://github.com/PlaceholderAPI/PlaceholderAPI/wiki/Placeholders#player) for `%player_name%`.

```yaml
left_click_commands:
  - '[close]'
  - '[console] consoledelegate %player_name% minecraft:tell %player_name% Team preference <d:choice[Blue,Gold]:Team -iv:ss>'
```

### zMenu

Use the [zMenu button options](https://github.com/Maxlego08/zMenu-Documentation/blob/english/configurations/buttons.md#console-commands) with its built-in `%player%` placeholder.

```yaml
close-inventory: true
console-commands:
  - 'consoledelegate %player% minecraft:tell %player% Party size <How many players? -iv:is>'
```

`consoledelegate` requires a console sender with `promptpaper.consoledelegate`. Keep the command and target under menu control. Delegated answers default to one argument with no leading `@`. Validate every answer before using console privileges. The bundled `ss` (letters and spaces) and `is` (digits) aliases are samples under `Input-Validation` in `prompt-config.yml`. If you removed them, use your own aliases.

## JavaScript validators

Under `Input-Validation` in `prompt-config.yml`, a validator can use `JS-Expression` in place of `Regex` or next to it. An answer passes when the expression returns `true`. This one accepts numbers from 1 to 64.

```yaml
Input-Validation:
  Stack-Size:
    Alias: stack
    JS-Expression: '%prompt_input% >= 1 && %prompt_input% <= 64'
    Err-Message: '&cEnter a number from 1 to 64.'
```

The JavaScript engine is not part of the plugin jar.

* The first server start with a JS validator downloads the engine from Maven Central, through the mirror Paper uses for plugin libraries. The server keeps it in its `libraries` folder and starts without the network after that. A start waits at most 30 seconds for the download.
* **Adding the first JS validator needs a server restart.** If the engine is not loaded, `/cmdp reload` refuses the change and the previous configuration stays active.
* Without the engine, for example when the download fails, JS validators reject every answer. Everything else works. The console names the affected validators at startup and says what to do. A server with no internet access can copy `libraries/org/openjdk` and `libraries/org/ow2` from a server that has the engine.

## Combine prompts and follow-up commands

### Delivery notice

This sends a notice and a receipt without moving items. Paste the entire line as a player.

```text
/minecraft:tell <d:tab[5]:Recipient> Delivery <d:title:Delivery && d:text:Item -field-iv:ss && d:text:Count -field-iv:is -str -timeout:60> <!minecraft:tell @s Sent {2} x {1} to {0}> <!!minecraft:tell @s Notice cancelled>
```

* The dialog applies `-str` to both inputs, then each row's `-field-iv` check. A block-wide `-iv:alias` also checks every input. On a failed check, the form reopens and earlier prompt answers stay in place.
* Errors identify the field by number and include static labels. If the label contains a placeholder such as `%player_name%`, the error uses the field number alone.
* Answers are numbered from zero. The recipient is `{0}`, item is `{1}` and count is `{2}`. Title and body rows take no answer slots.
* `<!...>` runs on completion. `<!!...>` runs on cancellation. The form has its own 60-second timeout.

### Reusable dialog

Add this object to the `prompts` array in `presets.json`, run `/cmdp reload` and use `<@delivery>` in place of the entire `<d:title:Delivery ...>` block above.

```json
{
  "type": "dialog",
  "id": "delivery",
  "title": "Delivery",
  "sanitize": true,
  "behavior": { "answer_type": "STRING", "timeout": 60 },
  "base": {
    "inputs": [
      { "label": "Item", "input_type": "text", "validator": "ss" },
      { "label": "Count", "input_type": "text", "validator": "is" }
    ]
  },
  "dialog_type": {
    "type": "confirmation",
    "confirm_action": { "label": "Send" },
    "cancel_action": { "label": "Cancel" }
  }
}
```

Use `behavior.validator` for a shared check and `base.inputs[].validator` for individual fields. The [preset schema](schema/presets.schema.json) describes the available options.

## Edit configuration in Studio

Open [CommandPrompter Studio](https://cmdp.cyr1en.dev), choose **Configuration** and import your server's `config.yml` and `prompt-config.yml`. No pairing is needed. Use **General** to set [timeout warnings](#sensitive-responses-and-timeouts) in `config.yml`. In **Player picker**, try a custom title and a three-row inventory. The preview updates as you edit these settings in `prompt-config.yml`.

```yaml
PlayerUI:
  Custom-Title: 'Choose a teammate'
  Size: 27
```

[Export and install the YAML files](docs/studio.md#install-configuration-files) to apply the changes. **Publish** only updates `presets.json`.

## Edit live presets

Run `cmdp studio` in the server console, open the one-time link and run the approval command shown in [CommandPrompter Studio](https://cmdp.cyr1en.dev). Edit a preset, review the changes and choose **Publish changes**. New prompts use the updated file immediately. Commands and approval gates require another console check.

Use `cmdp studio stop` to disconnect. See the [live editing guide](docs/studio.md) for permissions, backups and self-hosting.

## Sensitive responses and timeouts

* Add `-sensitive` to a prompt such as `<s:PIN -sensitive>`, or set `"sensitive": true` inside a preset's `behavior`. This suppresses CommandPrompter's entire `Show-Complete-Command` message, even after a command rewrite. New installs include it on `pin_prompt`. Update an existing PIN preset explicitly.
* **The actual command and follow-up actions still receive the answer.** This option does not mask the input screen, chat, approval text, error details, server logs or messages from other plugins. Keep sensitive values out of public actions.
* Warnings are off by default. In `config.yml`, set the seconds remaining at which players should be reminded, then run `/cmdp reload`.

```yaml
Prompt-Timeout: 60
Prompt-Timeout-Warnings: [30, 10, 5]
```

Use whole seconds from 1 to 3600. Each warning appears once per attempt. The plugin skips values at or above the current timeout. An empty list (`[]`) or a disabled timeout turns off reminders.

Select a bundled language with `Locale` in `config.yml`. Override `prompt.timeout_warning` in `plugins/CommandPrompterPaper/locales/messages_<locale>.properties` and keep `%seconds%` in the translation.

## Building

CommandPrompter uses Gradle as a project manager. You can build CommandPrompter for yourself by following the instructions below:

#### Requirements
* JDK 25
* Git

#### Compiling from source
```sh
git clone https://github.com/CyR1en/CommandPrompter.git
cd CommandPrompter/
./gradlew clean build
```

## Special Thanks To:
<div align="Left">
  <a href="https://www.gitbook.com/">
    <img width="230" src="https://i.imgur.com/SIPKmzS.png">
  </a>

  <p>This project owes a huge thanks to GitBook's fantastic <a href="https://docs.gitbook.com/account-management/plans/apply-for-the-non-profit-open-source-plan">Open Source License</a> and their amazing platform for creating beautiful and accessible documentation. Their dedication to open source and ease-of-use has been invaluable to this project's success!</p>

  <a href="https://lithiumhosting.com/">
    <img width="230" src="https://lithiumhosting.com/lithiumv8/images/svg/logo_horizontal_light.svg" />
  </a>

  <p>Lithium Hosting's invaluable support by providing a server to facilitate development. Their dedication to open source and the developer community has been instrumental in making this project possible.</p>
</div>

## License
CommandPrompter is licensed under the permissive [MIT license](LICENSE).
