#!/system/bin/sh
# fake-shell.sh - a minimal line editor that speaks the ime-sync protocol.
#
# This is NOT a shell. It exists so the IME harness can exercise the real TerminalView,
# TerminalEmulator and TerminalInputConnection on a phone with no Termux bootstrap:
# Android always has /system/bin/sh, and nothing else is needed.
#
# Written for mksh, which is what /system/bin/sh is on Android.
#
# PERFORMANCE NOTE, learned the hard way: nothing on the per-keystroke path may fork.
# An earlier version called `x=$(ord "$c")` per byte and rebuilt the base64 report on
# every edit - three forks per keystroke, which on a phone made the caret feel dead.
# Byte classification is therefore done with `case` against $'..' literals, and the
# report (which does fork, for base64) is emitted only when the terminal asks for it or
# at a new prompt.

ESC=$'\033'
CR=$'\r'
LF=$'\n'
TAB=$'\t'
DEL=$'\177'
BS=$'\010'
ETX=$'\003'
SOH=$'\001'
ENQ=$'\005'

PROMPT='harness$ '
BUF=''
CUR=0
HIST_INDEX=0
# Echoed back in every report so the terminal can tell a fresh reply from a stale one.
REPORT_ID=0

set -A HIST -- \
    'echo alpha bravo charlie' \
    'git commit --amend --no-edit' \
    'ls -la /data/data/com.termux/files'

set -A WORDS -- \
    '--dry-run' '--no-edit' '--amend' '/data/data/com.termux/files/usr' 'hostname'

report() {
    # OSC 7773 ; <id> ; <cursor in code points> ; <base64 of the line> BEL
    _b=$(printf '%s' "$BUF" | base64 | tr -d '\n')
    printf '\033]7773;%s;%s;%s\a' "$REPORT_ID" "$CUR" "$_b"
}

place_cursor() {
    # Absolute column (CHA), one sequence. Doing this as CR followed by CUF renders an
    # intermediate frame with the caret at column 0, which reads as the caret flashing to
    # the start of the line before landing.
    printf '\033[%dG' $(( ${#PROMPT} + CUR + 1 ))
}

redraw() {
    # Draw, then erase the tail. Erase-first leaves a blank frame on screen for a refresh,
    # which reads as the text blinking out and back on every keystroke.
    printf '\r%s%s\033[K' "$PROMPT" "$BUF"
    place_cursor
}

insert() {
    BUF="${BUF:0:CUR}$1${BUF:CUR}"
    CUR=$(( CUR + ${#1} ))
}

set_line() {
    BUF="$1"
    CUR=${#BUF}
}

backspace() {
    if [ "$CUR" -gt 0 ]; then
        BUF="${BUF:0:$(( CUR - 1 ))}${BUF:CUR}"
        CUR=$(( CUR - 1 ))
    fi
}

# Rewrites the line underneath the IME - the case stock Termux never reports.
complete_word() {
    _head="${BUF:0:CUR}"
    _tail="${BUF:CUR}"
    _last="${_head##* }"
    [ -n "$_last" ] || return 0
    for _w in "${WORDS[@]}"; do
        case "$_w" in
            "$_last"*)
                _prefix="${_head:0:$(( ${#_head} - ${#_last} ))}"
                BUF="$_prefix$_w$_tail"
                CUR=$(( ${#_prefix} + ${#_w} ))
                return 0
                ;;
        esac
    done
}

history_prev() {
    if [ "$HIST_INDEX" -lt "${#HIST[@]}" ]; then
        set_line "${HIST[$HIST_INDEX]}"
        HIST_INDEX=$(( HIST_INDEX + 1 ))
    fi
}

history_next() {
    if [ "$HIST_INDEX" -gt 0 ]; then
        HIST_INDEX=$(( HIST_INDEX - 1 ))
        if [ "$HIST_INDEX" -eq 0 ]; then set_line ''; else set_line "${HIST[$(( HIST_INDEX - 1 ))]}"; fi
    fi
}

accept_suggestion() {
    [ -n "$BUF" ] || return 0
    for _h in "${HIST[@]}"; do
        case "$_h" in
            "$BUF"*) set_line "$_h"; return 0 ;;
        esac
    done
}

read_paste() {
    _txt=''
    while IFS= read -r -N1 _c; do
        case "$_c" in
            "$ESC")
                # Swallow the rest of ESC [ 2 0 1 ~
                IFS= read -r -N1 _x; IFS= read -r -N1 _x; IFS= read -r -N1 _x
                IFS= read -r -N1 _x; IFS= read -r -N1 _x
                break
                ;;
        esac
        _txt="$_txt$_c"
    done
    insert "$_txt"
}

new_prompt() {
    # Both sides reset their report id at a prompt, so they cannot drift apart.
    REPORT_ID=0
    printf '\033]133;A\a'
    redraw
    report
}

handle_csi() {
    _params=''
    _final=''
    while IFS= read -r -N1 _c; do
        case "$_c" in
            [A-Za-z~]) _final="$_c"; break ;;
            *) _params="$_params$_c" ;;
        esac
    done
    case "$_params$_final" in
        D)  [ "$CUR" -gt 0 ] && CUR=$(( CUR - 1 )); place_cursor; return 0 ;;
        C)  [ "$CUR" -lt "${#BUF}" ] && CUR=$(( CUR + 1 )); place_cursor; return 0 ;;
        H)  CUR=0; place_cursor; return 0 ;;
        F)  CUR=${#BUF}; place_cursor; return 0 ;;
        A)  history_prev ;;
        B)  history_next ;;
        '3~')     [ "$CUR" -lt "${#BUF}" ] && BUF="${BUF:0:CUR}${BUF:$(( CUR + 1 ))}" ;;
        '200~')   read_paste ;;
        '77;81~') BUF=''; CUR=0 ;;
        '77;78~') complete_word ;;
        '77;79~') history_prev ;;
        '77;80~') accept_suggestion ;;
        '77;77;'*)
            # A query: adopt the id it carries and answer. No repaint - nothing changed.
            REPORT_ID="${_params#77;77;}"
            report
            return 0
            ;;
        *) return 0 ;;
    esac
    redraw
}

execute() {
    printf '\033]133;C\a'
    printf '\r\n'
    [ -n "$BUF" ] && printf 'ran: %s\r\n' "$BUF"
    BUF=''
    CUR=0
    HIST_INDEX=0
    new_prompt
}

# Raw mode: this program does its own line editing, so the pty must not do any.
stty raw -echo 2>/dev/null

printf '\033[2J\033[H'
printf 'IME harness %s\r\n' "${HARNESS_VERSION:-unknown}"
printf 'Not a real shell - a line editor for testing soft keyboards.\r\n'
printf 'Try: type fast, swipe a word, hold space to move the caret,\r\n'
printf 'press UP or TAB, then edit what appears.\r\n\r\n'
new_prompt

while IFS= read -r -N1 ch; do
    case "$ch" in
        "$ESC")        IFS= read -r -N1 c2; [ "$c2" = '[' ] && handle_csi ;;
        "$CR"|"$LF")   execute ;;
        "$TAB")        complete_word; redraw ;;
        "$DEL"|"$BS")  backspace; redraw ;;
        "$ETX")        BUF=''; CUR=0; redraw ;;
        "$SOH")        CUR=0; place_cursor ;;
        "$ENQ")        CUR=${#BUF}; place_cursor ;;
        [[:cntrl:]])   : ;;
        *)             insert "$ch"; redraw ;;
    esac
done
