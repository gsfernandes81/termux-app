#!/system/bin/sh
# fake-shell.sh - a minimal line editor that speaks the ime-sync protocol.
#
# This is NOT a shell. It exists so the IME harness can exercise the real TerminalView,
# TerminalEmulator and TerminalInputConnection on a phone that has no Termux bootstrap
# installed - Android always has /system/bin/sh, and nothing else is needed.
#
# It implements just enough of fish for the keyboard to be tested against: insertion,
# backspace, cursor movement, bracketed paste, and - the point of the exercise - three
# ways for the line to be rewritten underneath the IME (history recall, tab completion,
# accepting a suggestion).
#
# Written for mksh, which is what /system/bin/sh is on Android. Verified against mksh
# R59: `IFS= read -r -N1` preserves space, CR, LF and ESC as distinct bytes.

PROMPT='harness$ '
BUF=''
CUR=0
HIST_INDEX=0

set -A HIST -- \
    'echo alpha bravo charlie' \
    'git commit --amend --no-edit' \
    'ls -la /data/data/com.termux/files'

set -A WORDS -- \
    '--dry-run' '--no-edit' '--amend' '/data/data/com.termux/files/usr' 'hostname'

ord() { printf '%d' "'$1"; }

report() {
    # OSC 7773 ; <cursor in code points> ; <base64 of the line> BEL
    _b=$(printf '%s' "$BUF" | base64 | tr -d '\n')
    printf '\033]7773;%s;%s\a' "$CUR" "$_b"
}

place_cursor() {
    printf '\r'
    _n=$(( ${#PROMPT} + CUR ))
    # CSI C with a 0 argument still moves one column, so guard it.
    [ "$_n" -gt 0 ] && printf '\033[%dC' "$_n"
}

redraw() {
    # Draw, then erase the tail - never erase then draw. Erase-first leaves a blank frame on
    # screen for one refresh, which is what reads as the line flickering out and back on every
    # single keystroke.
    printf '\r%s%s\033[K' "$PROMPT" "$BUF"
    place_cursor
}

sync_all() { redraw; report; }

# A caret move changes no text, so repainting the line for one would flicker for nothing.
sync_cursor() { place_cursor; report; }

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

# Complete the word under the cursor from a canned list. Rewrites the line underneath
# the IME, which is exactly the case stock Termux never tells the keyboard about.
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

# The fish autosuggestion: if what you have typed is a prefix of something in history,
# adopt the whole thing.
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
        if [ "$(ord "$_c")" -eq 27 ]; then
            # Consume the rest of ESC [ 2 0 1 ~
            IFS= read -r -N1 _x; IFS= read -r -N1 _x; IFS= read -r -N1 _x
            IFS= read -r -N1 _x; IFS= read -r -N1 _x
            break
        fi
        _txt="$_txt$_c"
    done
    insert "$_txt"
}

handle_csi() {
    _params=''
    _final=''
    while IFS= read -r -N1 _c; do
        _cc=$(ord "$_c")
        if [ "$_cc" -ge 64 ] && [ "$_cc" -le 126 ]; then _final="$_c"; break; fi
        _params="$_params$_c"
    done
    case "$_params$_final" in
        D)  [ "$CUR" -gt 0 ] && CUR=$(( CUR - 1 )); sync_cursor; return 0 ;;
        C)  [ "$CUR" -lt "${#BUF}" ] && CUR=$(( CUR + 1 )); sync_cursor; return 0 ;;
        H)  CUR=0; sync_cursor; return 0 ;;
        F)  CUR=${#BUF}; sync_cursor; return 0 ;;
        A)  history_prev ;;
        B)  history_next ;;
        '3~')     [ "$CUR" -lt "${#BUF}" ] && BUF="${BUF:0:CUR}${BUF:$(( CUR + 1 ))}" ;;
        '200~')   read_paste ;;
        '77;77~') report; return 0 ;;   # a bare query: do not repaint
        '77;81~') BUF=''; CUR=0 ;;
        '77;78~') complete_word ;;
        '77;79~') history_prev ;;
        '77;80~') accept_suggestion ;;
        *) return 0 ;;
    esac
    sync_all
}

execute() {
    printf '\033]133;C\a'
    printf '\r\n'
    [ -n "$BUF" ] && printf 'ran: %s\r\n' "$BUF"
    BUF=''
    CUR=0
    HIST_INDEX=0
    printf '\033]133;A\a'
    sync_all
}

# Raw mode: this program does its own line editing, so the pty must not do any.
stty raw -echo 2>/dev/null

printf '\033[2J\033[H'
printf 'IME harness - not a real shell.\r\n'
printf 'Try: type, swipe a word, hold space to move the caret, press UP or TAB\r\n'
printf 'and then edit what appears.\r\n\r\n'
printf '\033]133;A\a'
sync_all

while IFS= read -r -N1 ch; do
    code=$(ord "$ch")
    case "$code" in
        27) IFS= read -r -N1 c2; [ "$c2" = '[' ] && handle_csi ;;
        13|10)  execute ;;
        9)      complete_word; sync_all ;;
        127|8)  backspace; sync_all ;;
        3)      BUF=''; CUR=0; sync_all ;;
        1)      CUR=0; sync_cursor ;;
        5)      CUR=${#BUF}; sync_cursor ;;
        *)      if [ "$code" -ge 32 ]; then insert "$ch"; sync_all; fi ;;
    esac
done
