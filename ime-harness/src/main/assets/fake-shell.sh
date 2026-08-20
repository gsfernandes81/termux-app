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
COLS=80
# Which row of the wrapped line the caret was left on. Repainting means going back to the FIRST
# row of the line, and the only way to find it is to remember how far down we are: CR returns to
# the start of the current row, so on a wrapped line it lands mid-line and paints the prompt and
# text a second time on the continuation row.
CARET_ROW=0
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

read_terminal_size() {
    # One fork, and only at startup or on a resize - never on the keystroke path.
    set -- $(stty size 2>/dev/null)
    [ -n "$2" ] && COLS="$2"
    [ "$COLS" -lt 20 ] && COLS=20
}

# Where the caret sits, in rows and columns from the start of the logical line.
caret_position() {
    _pos=$(( ${#PROMPT} + CUR ))
    _row=$(( _pos / COLS ))
    _col=$(( _pos % COLS ))
}

move_to_caret_row() {
    # $1 is the row we are on now; move to $_row and set the column.
    _delta=$(( _row - $1 ))
    [ "$_delta" -gt 0 ] && printf '\033[%dB' "$_delta"
    [ "$_delta" -lt 0 ] && printf '\033[%dA' $(( - _delta ))
    printf '\033[%dG' $(( _col + 1 ))
    CARET_ROW=$_row
}

redraw() {
    # Back to the first row of the logical line, then erase everything from there down: a plain
    # erase-to-end-of-line would leave the tail of a wrapped line behind.
    [ "$CARET_ROW" -gt 0 ] && printf '\033[%dA' "$CARET_ROW"
    printf '\r\033[J'
    printf '%s%s' "$PROMPT" "$BUF"

    _end=$(( ${#PROMPT} + ${#BUF} ))
    _end_row=$(( _end / COLS ))
    # When text ends exactly on a row boundary the terminal holds the wrap pending and leaves the
    # caret in the last column of the row it just filled, rather than at the start of the next.
    [ "$_end" -gt 0 ] && [ $(( _end % COLS )) -eq 0 ] && _end_row=$(( _end_row - 1 ))

    caret_position
    move_to_caret_row "$_end_row"
}

place_cursor() {
    # A caret move repaints nothing; it just walks from wherever the caret is to where it belongs.
    caret_position
    move_to_caret_row "$CARET_ROW"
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
    CARET_ROW=0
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
read_terminal_size
trap read_terminal_size WINCH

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
