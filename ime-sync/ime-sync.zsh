# ime-sync.zsh - zsh client for the soft-keyboard line mirror. Source from ~/.zshrc.
#
# The best-supported shell of the three, because ZLE has a hook the others do not:
# zle-line-pre-redraw fires on EVERY buffer change. So zsh reports its state as it
# happens and the terminal never has to poll - which also means no stale window, and
# the mirror stays correct during incremental search, where fish and bash both go dark.

__ime_report() {
  local payload
  payload=$(printf '%s' "$BUFFER" | base64 | tr -d '\n')
  printf '\e]7773;%s;%s;%s\a' "${__ime_id:-0}" "$CURSOR" "$payload"
}

__ime_pre_redraw() { __ime_report }
# add-zle-hook-widget, NOT `zle -N zle-line-pre-redraw`. That is a single global widget name and
# it is exactly what zsh-syntax-highlighting and zsh-autosuggestions install into; whichever is
# defined last silently replaces the other, so either the mirror stops reporting or the user's
# highlighting dies. The hook mechanism chains instead of replacing.
autoload -Uz add-zle-hook-widget
add-zle-hook-widget zle-line-pre-redraw __ime_pre_redraw

# Answering a query is still supported so the terminal can confirm the shell is listening.
__ime_query() {
  __ime_id="${KEYS##*;}"
  __ime_id="${__ime_id%\~}"
  __ime_report
}
zle -N __ime_query

__ime_clear() { BUFFER=""; CURSOR=0 }
zle -N __ime_clear

__ime_complete() { zle expand-or-complete }
zle -N __ime_complete
__ime_history_prev() { zle up-line-or-history }
zle -N __ime_history_prev

for i in 0 1 2 3 4 5 6 7; do bindkey "\e[77;77;$i~" __ime_query; done
bindkey "\e[77;81~" __ime_clear
bindkey "\e[77;78~" __ime_complete
bindkey "\e[77;79~" __ime_history_prev

# Prompt marks. The terminal will not write anything at a shell that has not reported,
# so these alone are inert.
autoload -Uz add-zsh-hook
add-zsh-hook precmd  '() { __ime_id=0; printf "\e]133;A\a" }'
add-zsh-hook preexec '() { printf "\e]133;C\a" }'
