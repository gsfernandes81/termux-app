# ime-sync.bash - bash client for the soft-keyboard line mirror. Source from ~/.bashrc.
#
# WORKS, WITH ONE REAL GAP. bind -x hands a shell function READLINE_LINE and
# READLINE_POINT, and assigning to them writes the live buffer back, so query, report and
# remote edit all work. Verified under a pty: typing, caret moves, terminal-driven clear
# and tab completion all report correctly.
#
# The gap: readline's incremental search (CTRL-R) runs its own key loop and does not
# dispatch bindings, so queries during a search go unanswered and the mirror silently
# goes stale. That is worse than it sounds - the terminal diffs edits against what it
# believes the shell holds, so editing after a search would compute the wrong keystrokes.
# A terminal supporting bash must therefore drop the mirror when a query goes unanswered,
# which it does not do yet. Until then treat this as a prototype.
#
# zsh has no such gap (see ime-sync.zsh) and fish's history pager has a milder version of
# the same problem.

__ime_report() {
  local payload
  payload=$(printf '%s' "$READLINE_LINE" | base64 | tr -d '\n')
  printf '\e]7773;%s;%s;%s\a' "$1" "$READLINE_POINT" "$payload"
}

__ime_clear() { READLINE_LINE=""; READLINE_POINT=0; }

# Bindings are installed here, at rc time, so if this file ran at all the terminal's
# commands will be understood - the terminal treats a report as that promise.
for __ime_i in 0 1 2 3 4 5 6 7; do
  bind -x "\"\e[77;77;$__ime_i~\": __ime_report $__ime_i"
done
unset __ime_i
bind -x '"\e[77;81~": __ime_clear'

# Prompt marks.
PROMPT_COMMAND='printf "\e]133;A\a"; '"${PROMPT_COMMAND:-}"
trap 'printf "\e]133;C\a"' DEBUG
