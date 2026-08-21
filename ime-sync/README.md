# Soft-keyboard line mirror (fish)

Makes Android keyboards treat the fish command line as an ordinary text field, without
replacing fish's line editor: fish still owns history, completion and autosuggestions.

## How it works

`ime-sync.fish` reports fish's line buffer and caret to the terminal over a private OSC
sequence. `TerminalEmulator` parses it; `TerminalView` keeps a mirror of that line and
serves it to the IME through `TerminalInputConnection`, calling
`InputMethodManager.updateSelection()` whenever fish rewrites the line. That notification
is what stock Termux never sends, and its absence is why keyboards lose track of the
command line after history recall or tab completion.

Edits from the keyboard are translated back into keystrokes fish would have received:
appends and end-of-line deletes go through as-is, anything else clears the line and
re-pastes it. The terminal then polls fish (`ESC[77;77~`) to reconcile.

## Scope

Active only while an integrated fish is at a prompt. Everything else — bash, a plain
`sh`, ssh without the integration, vim, `less`, password prompts, the alternate screen —
falls back to Termux's existing character-based input, unchanged.

## Install

    cp ime-sync/ime-sync.fish ~/.config/fish/conf.d/

Then restart fish. Nothing needs enabling on the app side; the terminal switches itself
on when it sees the first report.

## Other shells

The terminal side contains no fish-specific code: anything that emits OSC 7773 and the
OSC 133 prompt marks, and binds the private CSI commands, works. Clients:

| Shell | State | Notes |
|---|---|---|
| fish | `ime-sync.fish` | Reports on query and at each prompt. Inside the history pager queries go unanswered, so the terminal withdraws trust until it exits. |
| zsh  | `ime-sync.zsh`  | Best supported. `zle-line-pre-redraw` reports every buffer change, so no polling and no stale window - including during incremental search. |
| bash | `ime-sync.bash` | Works via `bind -x` + `READLINE_LINE`. CTRL-R's search loop does not dispatch bindings, so queries go unanswered during a search; the terminal times out and drops to plain character input for the duration rather than trusting a frozen mirror. |

## Safety

The terminal writes its private sequences only at a shell that has reported OSC 7773 at
the current prompt. This matters: OSC 133 prompt marks alone are a widely implemented
standard (iTerm2, VS Code, WezTerm, bash-preexec), and a shell that sets them without
speaking OSC 7773 has agreed to nothing. Writing a query at such a shell does not fail
quietly - the sequence is unbound, and both fish and readline paste its literal
characters into the user's command line.

For the same reason a client must install its bindings *before* it first reports.

## Trust

The terminal believes a report only when it answers the most recent query and nothing has been
written since that query went out, and it stops believing the mirror entirely when a query goes
unanswered. That last rule matters more than it sounds: edits are replayed as keystrokes computed
against what the terminal believes the shell holds, so a mirror that silently freezes produces
*wrong* keystrokes rather than none. Three real cases reach it - bash during CTRL-R, fish inside
its history pager, and any line whose reply exceeds the terminal's OSC length limit.

The rules live in `ShellLineMirrorState`, which has no Android dependencies and is unit tested on
the JVM against the failures that produced them.
