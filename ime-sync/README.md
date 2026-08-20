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
