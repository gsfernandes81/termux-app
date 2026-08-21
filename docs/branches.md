# Branches

Two, deliberately, because they have different futures.

## `ime-line-mirror` — the part worth proposing upstream

The feature and nothing else: OSC 7773 / OSC 133 parsing in `TerminalEmulator`,
`TerminalInputConnection`, the mirror in `TerminalView`, `ShellLineMirrorState` with its JVM
tests, and the `ime-sync/` shell clients.

Purely additive - 9 files, no deletions - and it builds and tests standalone against upstream
`master` with none of the tooling below present. Opt-in and inert without a cooperating shell, so
it changes nothing for anyone who does not install a client.

Upstream's own posture is worth knowing before spending effort here: ~40 commits in 20 months,
94 open pull requests, and no release since May 2025. A merge is a lottery ticket, not a plan.

## `claude/termux-keyboard-bash-fish-skx7y6` — this fork's tooling

Everything that exists because this is a fork, and that upstream has no reason to take:

| | |
|---|---|
| `.github/workflows/fork_build.yml` | builds every branch, signs with a keystore from repository secrets |
| `app/build.gradle` signing config | upstream's release build has none by design; F-Droid signs it |
| `ime-harness/` | a separate app that drives the real input path against `/system/bin/sh`, so a keyboard can be tested without a bootstrap or an uninstall |
| `tools/apk-delta.sh`, `docs/swap.md` | swapping to this fork without re-downloading, and ~330 KB updates instead of 36.8 MB |

This branch contains `ime-line-mirror` plus the above. Develop the feature here if that is
convenient, but keep the split intact: anything touching the four rows in that table does not
belong on the upstream branch.

The APKs built here are ordinary builds. There is no stripped-bootstrap variant: it would shrink
the first download from 36.8 MB to under 10 MB, but it leaves a Termux that cannot recover on its
own if the `$PREFIX` restore fails, which is precisely the situation a limited connection makes
expensive.
