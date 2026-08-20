# ime-sync.fish — shell half of the Termux soft-keyboard line mirror.
#
# Install to ~/.config/fish/conf.d/ime-sync.fish
#
# Termux's terminal view normally tells Android it is an empty text field, so soft
# keyboards cannot gesture-type, autocorrect, delete by word or move the cursor by
# gesture, and they lose track entirely whenever fish rewrites the line (history
# recall, tab completion, accepting an autosuggestion).
#
# This reports fish's line-editor state to the terminal so it can present a real
# document to the IME, and accepts a few commands back.
#
#   shell -> terminal
#     OSC 133;A                      prompt drawn; a line editor owns the terminal
#     OSC 133;C                      command running; the mirror is invalid
#     OSC 7773;<id>;<cursor>;<base64>  the line buffer and caret, stamped with the id of
#                                      the query it answers (0 at a fresh prompt)
#
#   terminal -> shell
#     ESC [77;77;<id>~  report state now, echoing <id> back
#     ESC [77;81~   clear the line
#     ESC [77;78~   complete            (so the terminal can offer a TAB affordance)
#     ESC [77;79~   history-search-backward
#     ESC [77;80~   accept-autosuggestion
#
# The cursor is reported in CODE POINTS, which is what `commandline -C` counts; the
# terminal converts to UTF-16 offsets on its side.

function __ime_sync --description 'report fish line editor state to the terminal'
    # $argv[1] is the id of the query being answered, so the terminal can discard a reply
    # that describes the line as it was before keystrokes still in flight.
    set -l id 0
    test (count $argv) -gt 0; and set id $argv[1]
    # base64 so that ';', newlines and ESC in a command line cannot break the parse.
    # printf '%s' (not echo) to avoid a trailing newline inside the payload; base64
    # line-wraps by default and `-w0` is not portable, so unwrap by hand.
    set -l payload (printf '%s' (commandline) | base64 | string join '')
    printf '\e]7773;%s;%s;%s\a' $id (commandline -C) $payload
end

function fish_user_key_bindings --description 'runs AFTER fish installs its ~124 defaults'
    # These must live here rather than at the top level of a conf.d file: fish installs
    # its default bindings after conf.d is sourced and would overwrite anything earlier.
    for m in (bind --list-modes)
        # One binding per rotating query id. A key sequence cannot carry a parameter, so the
        # small fixed set is what makes an id possible on the fish side at all.
        for i in 0 1 2 3 4 5 6 7
            bind -M $m \e\[77\;77\;$i~ "__ime_sync $i"
        end
        bind -M $m \e\[77\;81~ 'commandline -r ""; commandline -C 0'
        # `commandline -f X` QUEUES X: it has not run when the binding returns, so these
        # deliberately do not sync inline. The terminal polls with ESC[77;77~ afterwards.
        bind -M $m \e\[77\;78~ 'commandline -f complete'
        bind -M $m \e\[77\;79~ 'commandline -f history-search-backward'
        bind -M $m \e\[77\;80~ 'commandline -f accept-autosuggestion'
    end
end

function __ime_prompt --on-event fish_prompt --description 'mirror becomes valid'
    # Both sides reset the id at a prompt boundary so they cannot drift apart.
    printf '\e]133;A\a'
    __ime_sync 0
end

function __ime_preexec --on-event fish_preexec --description 'mirror becomes invalid'
    printf '\e]133;C\a'
end
