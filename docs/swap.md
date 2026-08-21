# Swapping to this fork without spending data

The one unavoidable download is the APKs themselves. Everything you have installed inside Termux
can be carried across untouched, so no package is ever re-fetched.

## What it costs

| | Size | When |
|---|---|---|
| termux-app, arm64-v8a | 36.8 MB | once |
| Termux:Tasker | 7.5 MB | once |
| Termux:Widget | 10.8 MB | once, optional |
| every later app update | ~330 KB | as a patch, see below |

All three are signed with the same key (`app/testkey_untrusted.jks`, committed to each repo), which
is what `android:sharedUserId="com.termux"` requires. Verified: all three built APKs report the
certificate digest `b6da0148…`.

That key is public. Fine for a machine you are testing on; for anything else, build with your own
keystore (see `.github/workflows/fork_build.yml`) and rebuild the plugins with the same one.

## Backup: everything, no network

`$PREFIX` is where `pkg install` puts things, so backing it up alongside `$HOME` means nothing has
to be downloaded again on the other side.

Check the size first - this lands on shared storage, not in your data allowance:

    du -sh /data/data/com.termux/files

Then, in your **current** Termux:

    termux-setup-storage        # if you have not already
    tar -zcf /sdcard/termux-backup.tar.gz -C /data/data/com.termux \
        --exclude='files/usr/tmp/*' --exclude='files/usr-staging' \
        ./files ./shared_prefs

Back up `files/` whole rather than `files/home` and `files/usr` individually. Termux also defines
`files/apps/<package>` (`TermuxConstants.TERMUX_APPS_DIR_PATH`), which is under neither, and taking
the parent means anything added there later is covered without having to notice.

`shared_prefs/` is the app's own settings - font size, keyboard toggles, session state - and lives
outside `files/` entirely. Termux's shell runs as the app's own uid so it can read it; if `ls`
denies it, skip it, the only loss is app settings.

That covers installed packages, `~/.termux/termux.properties`, the extra-keys row,
`~/.termux/tasker/` scripts, `~/.shortcuts`, `~/.termux/boot/`, shell history and ssh keys.

## What a backup cannot carry

- **App-private external storage.** `~/storage/external-1` points into
  `/storage/<card>/Android/data/com.termux/`, which Android deletes on uninstall. Copy anything
  there to `/sdcard` first. The other `~/storage` links (shared, downloads, dcim, ...) point at
  shared storage and survive.
- **Granted permissions.** Storage, notifications, battery-optimisation exemption, Draw-over-apps
  for Termux:Tasker foreground commands, and Tasker's `com.termux.permission.RUN_COMMAND` grant all
  have to be given again.
- **Home-screen widgets and shortcuts.** The launcher entries break; the scripts behind them are in
  `~/.shortcuts` and come back with the backup.

**Verify the archive before you uninstall anything** - an uninstall wipes
`/data/data/com.termux` and there is no second chance:

    tar -tzf /sdcard/termux-backup.tar.gz | wc -l
    ls -lh /sdcard/termux-backup.tar.gz

## Swap

1. Uninstall Termux and every Termux plugin. The backup is on `/sdcard` and survives this.
2. Install `termux-app_*_arm64-v8a.apk`, then the plugins.
3. Launch Termux once and let it unpack its bootstrap. Then quit it.

## Restore

In the new Termux:

    tar -zxf /sdcard/termux-backup.tar.gz -C /data/data/com.termux \
        --recursive-unlink --preserve-permissions

Force-stop Termux and reopen it afterwards: `shared_prefs` is cached in memory by the running app,
which would otherwise write its own copy back over the restored one on exit.

This replaces the freshly unpacked `$PREFIX` with yours. It is what the Termux wiki recommends, and
it is doing something slightly alarming - `tar` lives in the directory it is replacing. It works
because the binary is already loaded, but if it does fail partway you can recover by clearing the
app's data and letting it unpack a fresh bootstrap, then trying again with Android's own tar, which
lives outside `$PREFIX`:

    /system/bin/toybox tar xzf /sdcard/termux-backup.tar.gz -C /data/data/com.termux

Restart Termux afterwards. Nothing needs reinstalling.

## Later updates: patches, not APKs

Keep the APK you installed from. Every subsequent version ships as an xdelta patch against it:

    pkg install xdelta3
    tools/apk-delta.sh apply termux-app_v1.apk update.xdelta termux-app_v2.apk
    sha256sum termux-app_v2.apk        # must match the published digest

Then install the result. A code-only change measured 334 KB against a 36.8 MB APK - the bootstrap
is 29 MB of it and is byte-identical between builds, so the patch only carries the dex that
changed. Applying it reproduces the APK exactly, signature included, so it installs as an ordinary
update over the previous version.

Patches are computed against one baseline, not chained, so they do not have to be applied in order
- but they do grow as the build diverges from that baseline. When one gets large, take a fresh full
APK and use it as the new baseline.
