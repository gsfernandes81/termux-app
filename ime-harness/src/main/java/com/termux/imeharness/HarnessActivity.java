package com.termux.imeharness;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.Toast;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * A throwaway app for putting a real soft keyboard against the real
 * {@link com.termux.view.TerminalView} input path.
 *
 * <p>The thing worth testing on hardware is how a given keyboard behaves against
 * {@code TerminalInputConnection} - whether gesture typing, autocorrect, word deletion and the
 * spacebar caret gesture do the right thing, and whether the keyboard keeps up when the shell
 * rewrites the line underneath it. None of that needs fish, or a bootstrap, or Termux itself.
 *
 * <p>So this hosts the real view, emulator and pty, and runs {@code assets/fake-shell.sh} under
 * {@code /system/bin/sh} - present on every Android device. That script is a small line editor
 * speaking the same OSC 7773 / OSC 133 protocol as {@code ime-sync.fish}, with canned history and
 * completion so the "shell rewrote the line" paths can be triggered on demand.
 *
 * <p>Different applicationId, no {@code sharedUserId}: installs beside a real Termux and touches
 * nothing of it.
 */
public final class HarnessActivity extends Activity {

    private static final String LOG_TAG = "ImeHarness";
    private static final String SCRIPT_ASSET = "fake-shell.sh";

    private TerminalView mTerminalView;
    private TerminalSession mSession;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mTerminalView = new TerminalView(this, null);
        mTerminalView.setBackgroundColor(Color.BLACK);
        mTerminalView.setKeepScreenOn(true);
        // TerminalView never makes itself focusable - the app does it in its XML layout
        // (android:focusableInTouchMode="true" in activity_termux.xml). Constructing the view in
        // code skips that, requestFocus() then does nothing, and no IME ever attaches.
        mTerminalView.setFocusable(true);
        mTerminalView.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mTerminalView.setDefaultFocusHighlightEnabled(false);
        }
        // Must precede layout: setTextSize is what constructs the renderer, and updateSize()
        // dereferences it as soon as the view has a width.
        mTerminalView.setTextSize(dpToPx(9));
        mTerminalView.setTerminalViewClient(new HarnessViewClient());
        // The whole point of the harness is seeing what a real keyboard does, so log it here.
        // adb logcat -s TerminalView:I ImeHarness:I
        mTerminalView.setIsTerminalViewKeyLoggingEnabled(true);
        setContentView(mTerminalView);

        // attachSession -> updateSize needs a laid-out view, so wait for the first pass.
        mTerminalView.post(this::startSession);
    }

    private void startSession() {
        File script;
        try {
            script = extractScript();
        } catch (IOException e) {
            Log.e(LOG_TAG, "Could not unpack " + SCRIPT_ASSET, e);
            finish();
            return;
        }

        String home = getFilesDir().getAbsolutePath();
        String version = BuildConfig.VERSION_NAME + "+" + BuildConfig.HARNESS_REVISION;
        Log.i(LOG_TAG, "IME harness " + version + " starting");
        String[] env = {
            "TERM=xterm-256color",
            "HOME=" + home,
            "PATH=/system/bin",
            "LANG=en_US.UTF-8",
            // The banner is printed by the shell script, so hand the version to it.
            "HARNESS_VERSION=" + version,
        };
        // args is argv verbatim - the JNI passes it straight to execvp - so argv[0] is ours to
        // supply.
        String[] args = {"sh", script.getAbsolutePath()};

        mSession = new TerminalSession("/system/bin/sh", home, args, env, 2000, new HarnessSessionClient());
        mTerminalView.attachSession(mSession);
        mTerminalView.requestFocus();
        showKeyboard();
    }

    private File extractScript() throws IOException {
        File out = new File(getFilesDir(), SCRIPT_ASSET);
        try (InputStream in = getAssets().open(SCRIPT_ASSET);
             OutputStream os = new FileOutputStream(out)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) os.write(buffer, 0, read);
        }
        return out;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // showSoftInput is ignored while the window is not focused, which is still the case when
        // onCreate's post() runs. This is the first point at which it reliably takes.
        if (hasFocus) showKeyboard();
    }

    private void showKeyboard() {
        mTerminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        if (!imm.showSoftInput(mTerminalView, InputMethodManager.SHOW_IMPLICIT)) {
            // Racing the window becoming focusable; one retry is enough in practice.
            mTerminalView.postDelayed(
                () -> imm.showSoftInput(mTerminalView, InputMethodManager.SHOW_IMPLICIT), 250);
        }
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mSession != null) mSession.finishIfRunning();
    }

    /** Everything here is either a no-op or the smallest thing that keeps the view usable. */
    private final class HarnessViewClient implements TerminalViewClient {

        @Override public float onScale(float scale) { return 1.0f; }

        @Override public void onSingleTapUp(MotionEvent e) { showKeyboard(); }

        @Override public boolean shouldBackButtonBeMappedToEscape() { return false; }

        // Left false deliberately: this is the setting that swaps the terminal to
        // TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, which suppresses exactly the keyboard features
        // the harness exists to test.
        @Override public boolean shouldEnforceCharBasedInput() { return false; }

        @Override public boolean shouldUseCtrlSpaceWorkaround() { return false; }

        @Override public boolean isTerminalViewSelected() { return true; }

        @Override public void copyModeChanged(boolean copyMode) { }

        @Override public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) { return false; }

        @Override public boolean onKeyUp(int keyCode, KeyEvent e) { return false; }

        @Override public boolean onLongPress(MotionEvent event) { return false; }

        @Override public boolean readControlKey() { return false; }

        @Override public boolean readAltKey() { return false; }

        @Override public boolean readShiftKey() { return false; }

        @Override public boolean readFnKey() { return false; }

        @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) { return false; }

        @Override public void onEmulatorSet() { }

        @Override public void logError(String tag, String message) { Log.e(tag, message); }

        @Override public void logWarn(String tag, String message) { Log.w(tag, message); }

        @Override public void logInfo(String tag, String message) { Log.i(tag, message); }

        @Override public void logDebug(String tag, String message) { Log.d(tag, message); }

        @Override public void logVerbose(String tag, String message) { Log.v(tag, message); }

        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { Log.e(tag, message, e); }

        @Override public void logStackTrace(String tag, Exception e) { Log.e(tag, "", e); }
    }

    private final class HarnessSessionClient implements TerminalSessionClient {

        @Override public void onTextChanged(@NonNull TerminalSession changedSession) {
            mTerminalView.onScreenUpdated();
        }

        @Override public void onTitleChanged(@NonNull TerminalSession changedSession) { }

        @Override public void onSessionFinished(@NonNull TerminalSession finishedSession) {
            // Deliberately not finish(): if /system/bin/sh or the script fails to start, silently
            // closing the activity is indistinguishable from the app never having worked.
            Toast.makeText(HarnessActivity.this,
                "Shell exited (status " + finishedSession.getExitStatus() + ")", Toast.LENGTH_LONG).show();
        }

        @Override public void onCopyTextToClipboard(@NonNull TerminalSession session, String text) { }

        @Override public void onPasteTextFromClipboard(@Nullable TerminalSession session) { }

        @Override public void onBell(@NonNull TerminalSession session) { }

        @Override public void onColorsChanged(@NonNull TerminalSession session) { }

        @Override public void onTerminalCursorStateChange(boolean state) { }

        @Override public void setTerminalShellPid(@NonNull TerminalSession session, int pid) { }

        @Override public Integer getTerminalCursorStyle() { return null; }

        @Override public void logError(String tag, String message) { Log.e(tag, message); }

        @Override public void logWarn(String tag, String message) { Log.w(tag, message); }

        @Override public void logInfo(String tag, String message) { Log.i(tag, message); }

        @Override public void logDebug(String tag, String message) { Log.d(tag, message); }

        @Override public void logVerbose(String tag, String message) { Log.v(tag, message); }

        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) { Log.e(tag, message, e); }

        @Override public void logStackTrace(String tag, Exception e) { Log.e(tag, "", e); }
    }
}
