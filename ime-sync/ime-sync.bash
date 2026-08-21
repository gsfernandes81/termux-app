# ime-sync.bash - bash client for the soft-keyboard line mirror. Source from ~/.bashrc.
#
# bind -x hands a shell function READLINE_LINE and READLINE_POINT, and assigning to them writes
# the live buffer back, so query, report and remote edit all work.
#
# KNOWN GAP: readline's incremental search (CTRL-R) runs its own key loop and does not dispatch
# bindings, so queries during a search go unanswered. The terminal withdraws trust in the mirror
# when a query times out, so this degrades to plain character input rather than corrupting the
# line - but the mirror is unavailable for the duration of a search. zsh has no such gap.

__ime_report() {
  local payload
  payload=$(printf '%s' "${READLINE_LINE-}" | base64 | tr -d '\n')
  printf '\e]7773;%s;%s;%s\a' "$1" "${READLINE_POINT-0}" "$payload"
}

__ime_clear() { READLINE_LINE=""; READLINE_POINT=0; }

# Bindings are installed here, at rc time, so if this file ran at all the terminal's commands will
# be understood. The terminal treats a report as exactly that promise, which is why the prompt
# hook below reports only after this loop has run.
for __ime_i in 0 1 2 3 4 5 6 7; do
  bind -x "\"\e[77;77;$__ime_i~\": __ime_report $__ime_i"
done
unset __ime_i
bind -x '"\e[77;81~": __ime_clear'

__ime_in_prompt=0

__ime_prompt() {
  printf '\e]133;A\a'
  # Report unprompted at every prompt. Without this the mirror can never start: the terminal only
  # queries a shell that has already reported, and this client otherwise reports only in reply to
  # a query. READLINE_LINE is unset out here, which is correct - the line really is empty.
  __ime_report 0
  __ime_in_prompt=1
}

__ime_preexec() {
  # The DEBUG trap fires for every command, including the ones making up PROMPT_COMMAND itself.
  # Emitting the command-start mark for those would leave the shell marked as running a command
  # while it sits at a prompt, and the mirror would never be valid.
  case "$BASH_COMMAND" in __ime_*) return ;; esac
  [ -n "${COMP_LINE-}" ] && return          # completion, not a command
  [ "$__ime_in_prompt" = 1 ] || return
  __ime_in_prompt=0
  printf '\e]133;C\a'
}

trap '__ime_preexec' DEBUG
# APPEND, not prepend, and preserve whatever the user already had. Order matters: this hook arms
# the DEBUG trap, so anything in PROMPT_COMMAND running after it looks like the user's command and
# emits the command-start mark - leaving the shell marked as busy while it sits at a prompt, and
# the mirror permanently invalid. Verified: with a pre-existing PROMPT_COMMAND, prepending emits
# "A C" at every prompt instead of "A".
case "${PROMPT_COMMAND-}" in
  *__ime_prompt*) ;;
  *) PROMPT_COMMAND="${PROMPT_COMMAND:+$PROMPT_COMMAND; }__ime_prompt" ;;
esac
