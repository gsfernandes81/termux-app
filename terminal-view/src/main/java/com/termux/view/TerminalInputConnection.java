package com.termux.view;

import android.annotation.TargetApi;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.CompletionInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;

/**
 * An {@link android.view.inputmethod.InputConnection} that presents the shell's line editor to the
 * IME as an ordinary text field.
 *
 * <p>Termux's default input connection answers every query with an empty document, which is why
 * soft keyboards cannot do gesture typing, autocorrect, word-level deletion or cursor gestures in
 * the terminal: those features are all implemented by the IME against {@code getTextBeforeCursor()}
 * and friends. This class instead serves a <em>mirror</em> of the shell's own line buffer, which the
 * shell reports over the private OSC 7773 sequence (see {@code ime-sync.fish}).
 *
 * <p>Three copies of the line exist at once: the IME's, this mirror, and the shell's. The shell is
 * authoritative. Edits from the IME are applied to the mirror optimistically so the keyboard stays
 * responsive, translated into keystrokes for the shell, and then reconciled when the shell reports
 * its new state. {@link #LOCAL_EDIT_WINDOW_MS} exists so a report that was already in flight when we
 * wrote does not clobber an edit the user just made.
 *
 * <p>This connection is only ever handed out while
 * {@link com.termux.terminal.TerminalEmulator#isShellLineValid()} holds. With no shell integration —
 * a plain {@code sh}, an ssh session, vim, a password prompt — {@link TerminalView} returns its
 * original character-based connection instead and behaviour is unchanged.
 */
final class TerminalInputConnection extends BaseInputConnection {

    private static final String ESC = "\033";
    private static final String CURSOR_LEFT = ESC + "[D";
    private static final String CURSOR_RIGHT = ESC + "[C";
    private static final String BRACKETED_PASTE_START = ESC + "[200~";
    private static final String BRACKETED_PASTE_END = ESC + "[201~";
    /** DEL, which is what a terminal backspace key actually sends. */
    private static final String DEL = "\177";

    private final TerminalView mView;

    /** The mirror. Kept equal to the shell's line except during {@link #LOCAL_EDIT_WINDOW_MS}. */
    private final SpannableStringBuilder mText = new SpannableStringBuilder();
    private int mCursor;

    /** Composing region (gesture typing / CJK), or -1 when there is none. */
    private int mComposingStart = -1;
    private int mComposingEnd = -1;

    /** Set when the IME asked to be told about text changes, not just to be able to read them. */
    private boolean mMonitorExtracted;
    private int mExtractedToken;

    /**
     * What the shell's line will be once every byte we have written has been processed.
     *
     * <p>Outgoing edits MUST be diffed against this and not against the shell's last report.
     * Reports lag behind by a pty round trip, so during fast typing several edits are computed
     * from the same stale line: diffing "he" against a shell we still believe is empty re-sends
     * the "h", giving "hhe". The same staleness makes caret moves overshoot and then fail the
     * fast-path tests, falling into the clear-and-repaste branch - which is the caret teleporting
     * to the end of the line and the text blinking out and back.
     */
    private String mPendingLine = "";
    private int mPendingCursor;

    /**
     * Cleared when the IME session ends. The framework can keep dispatching to a connection after
     * the view has moved on, so this object has to know it is finished.
     */
    private boolean mClosed;

    TerminalInputConnection(TerminalView view) {
        super(view, true);
        mView = view;
    }

    @Override
    public void closeConnection() {
        mClosed = true;
        super.closeConnection();
    }

    /**
     * Whether it is still safe to write to the shell. Checked before every write rather than
     * relying on the view having dropped its reference: an unbound escape sequence is pasted into
     * the command line as literal text by both fish and readline, so writing to a shell that has
     * stopped listening - because a command started, or the session changed - corrupts input.
     */
    private boolean canWriteToShell() {
        return !mClosed && mView.isShellLineMirrorActive(this);
    }

    /* ---------------------------------------------------------------- incoming, from the shell */

    /**
     * Adopt the shell's line as the mirror. Called when the emulator reports a new line, and
     * unconditionally when the prompt changes, since at that point nothing local can still be
     * pending.
     *
     * @return whether the mirror changed and the IME needs telling.
     */
    boolean adoptShellLine(String line, int cursor) {
        // Whether this report is safe to believe is decided by the view, which knows whether any
        // of our writes are still in flight - see TerminalView.syncShellLineMirror().
        cursor = clamp(cursor, 0, line.length());
        mPendingLine = line;
        mPendingCursor = cursor;

        boolean textChanged = !TextUtils.equals(mText, line);
        if (!textChanged && mCursor == cursor) return false;

        if (textChanged) {
            mText.clear();
            mText.append(line);
            // Only a change to the TEXT makes a composing run meaningless. Clearing it for a
            // cursor-only report tells the IME its composition ended when it did not, and the IME
            // then freezes its idea of the current word at whatever length it had at that instant:
            // autocorrect a word to a longer one and the next delete-word gesture removes the
            // pre-correction length, leaving the tail behind. The cursor moves on its own during
            // ordinary composing, so this fired constantly.
            mComposingStart = mComposingEnd = -1;
        } else if (mComposingEnd > line.length()) {
            // Same text, but the run no longer fits - drop it rather than report a bad range.
            mComposingStart = mComposingEnd = -1;
        }
        mCursor = cursor;
        return true;
    }

    /** Push the current mirror at the IME. This is the notification Termux never used to send. */
    void notifyImeOfChange(InputMethodManager imm) {
        if (imm == null) return;
        int cursor = clamp(mCursor, 0, mText.length());
        // Never report a composing run that no longer fits the text: an IME told its candidate
        // region sits past the end of the document is being handed a contradiction.
        int composingStart = mComposingStart;
        int composingEnd = mComposingEnd;
        if (composingStart < 0 || composingEnd > mText.length() || composingStart > composingEnd) {
            composingStart = composingEnd = -1;
        }
        imm.updateSelection(mView, cursor, cursor, composingStart, composingEnd);
        if (mMonitorExtracted) {
            imm.updateExtractedText(mView, mExtractedToken, buildExtractedText());
        }
    }

    /* ------------------------------------------------------------------------ reading the text */

    // The IME marshals whatever these return across a binder into its own process. Hand back
    // plain Strings rather than slices of the SpannableStringBuilder: a Spanned carrying spans an
    // IME does not expect is a documented way to crash the keyboard rather than this app, and the
    // mirror has no styling worth preserving anyway.

    @Override
    public CharSequence getTextBeforeCursor(int length, int flags) {
        mView.logImeCall("getTextBeforeCursor(" + length + ") " + describe());
        if (length < 0) return null;
        int start = clamp(mCursor - length, 0, mText.length());
        int end = clamp(mCursor, start, mText.length());
        return mText.subSequence(start, end).toString();
    }

    @Override
    public CharSequence getTextAfterCursor(int length, int flags) {
        if (length < 0) return null;
        int start = clamp(mCursor, 0, mText.length());
        int end = clamp(mCursor + length, start, mText.length());
        return mText.subSequence(start, end).toString();
    }

    @Override
    public CharSequence getSelectedText(int flags) {
        // The mirror has a cursor but no selection: a terminal line editor has no selection concept
        // we can round-trip. Returning null tells the IME there is nothing selected, which is true.
        return null;
    }

    @TargetApi(Build.VERSION_CODES.S)
    @Override
    public SurroundingText getSurroundingText(int beforeLength, int afterLength, int flags) {
        if (beforeLength < 0 || afterLength < 0) return null;
        int start = clamp(mCursor - beforeLength, 0, mText.length());
        int end = clamp(mCursor + afterLength, start, mText.length());
        int relativeCursor = clamp(mCursor - start, 0, end - start);
        // The SurroundingText constructor rejects a selection outside the text it is given, so
        // build it defensively; returning null just means the IME falls back to the getText* pair.
        try {
            return new SurroundingText(mText.subSequence(start, end).toString(),
                relativeCursor, relativeCursor, start);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public ExtractedText getExtractedText(ExtractedTextRequest request, int flags) {
        if (request == null) return null;
        if ((flags & InputConnection.GET_EXTRACTED_TEXT_MONITOR) != 0) {
            mMonitorExtracted = true;
            mExtractedToken = request.token;
        }
        return buildExtractedText();
    }

    private ExtractedText buildExtractedText() {
        ExtractedText extracted = new ExtractedText();
        extracted.text = mText.toString();
        extracted.startOffset = 0;
        extracted.partialStartOffset = -1;
        extracted.partialEndOffset = -1;
        int cursor = clamp(mCursor, 0, mText.length());
        extracted.selectionStart = cursor;
        extracted.selectionEnd = cursor;
        extracted.flags = ExtractedText.FLAG_SINGLE_LINE;
        return extracted;
    }

    @Override
    public int getCursorCapsMode(int reqModes) {
        // Shell commands are case-sensitive and overwhelmingly lower case. Reporting no caps mode
        // stops keyboards auto-capitalising the first word of every command.
        return 0;
    }

    /* ----------------------------------------------------------------------- editing, from IME */

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        mView.logImeCall("commitText(\"" + text + "\", " + newCursorPosition + ") " + describe());
        replaceComposingOrCursorRun(text, true);
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        mView.logImeCall("setComposingText(\"" + text + "\", " + newCursorPosition + ") " + describe());
        replaceComposingOrCursorRun(text, false);
        return true;
    }

    @Override
    public boolean setComposingRegion(int start, int end) {
        mView.logImeCall("setComposingRegion(" + start + ", " + end + ") " + describe());
        mComposingStart = clamp(Math.min(start, end), 0, mText.length());
        mComposingEnd = clamp(Math.max(start, end), 0, mText.length());
        return true;
    }

    @Override
    public boolean finishComposingText() {
        mView.logImeCall("finishComposingText() " + describe());
        mComposingStart = mComposingEnd = -1;
        return true;
    }

    /**
     * The single edit primitive: replace the composing run (or nothing, at the cursor) with
     * {@code text}, then make the shell agree.
     */
    private void replaceComposingOrCursorRun(CharSequence text, boolean commit) {
        if (text == null) text = "";
        int start = mComposingStart >= 0 ? mComposingStart : mCursor;
        int end = mComposingEnd >= 0 ? mComposingEnd : mCursor;
        start = clamp(start, 0, mText.length());
        end = clamp(Math.max(start, end), 0, mText.length());

        // A newline is the IME's way of saying "run it" - never put one in the buffer.
        int newline = TextUtils.indexOf(text, '\n');
        if (newline >= 0) {
            CharSequence head = text.subSequence(0, newline);
            mText.replace(start, end, head);
            mCursor = start + head.length();
            mComposingStart = mComposingEnd = -1;
            pushToShell();
            if (canWriteToShell()) mView.sendShellLineBytes("\r");
            return;
        }

        mText.replace(start, end, text);
        mCursor = start + text.length();
        if (commit) {
            mComposingStart = mComposingEnd = -1;
        } else {
            mComposingStart = start;
            mComposingEnd = start + text.length();
        }
        pushToShell();
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        mView.logImeCall("deleteSurroundingText(" + beforeLength + ", " + afterLength + ") " + describe());
        if (beforeLength < 0 || afterLength < 0) return false;
        int start = Math.max(0, mCursor - beforeLength);
        int end = Math.min(mText.length(), mCursor + afterLength);
        if (start == end) return true;
        boolean hadComposing = mComposingStart >= 0;
        mText.delete(start, end);
        mCursor = start;
        mComposingStart = mComposingEnd = -1;
        pushToShell();
        if (hadComposing) {
            // The composing run is gone. An IME that still believes one exists treats its next
            // setComposingText as a replacement of a range that is no longer there, which inserts
            // the corrected word instead of replacing the original: "hello" becomes "hellhelloo".
            notifyImeOfChange(mView.getInputMethodManager());
        }
        return true;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        // Approximating in chars is wrong only for astral-plane text, which does not appear on a
        // command line often enough to justify a second code path.
        return deleteSurroundingText(beforeLength, afterLength);
    }

    @Override
    public boolean setSelection(int start, int end) {
        mView.logImeCall("setSelection(" + start + ", " + end + ") " + describe());
        // This is the spacebar-hold cursor gesture, and the tap-to-place caret. There is no
        // selection to set, so honour the caret and drop the range.
        int target = clamp(end, 0, mText.length());
        if (target == mCursor) return true;
        mCursor = target;
        mComposingStart = mComposingEnd = -1;
        pushToShell();
        return true;
    }

    @Override
    public boolean performEditorAction(int editorAction) {
        if (!canWriteToShell()) return false;
        mView.sendShellLineBytes("\r");
        mView.scheduleShellLinePoll();
        return true;
    }

    @Override
    public boolean commitCompletion(CompletionInfo text) {
        return false;
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        // Deliberately unchanged: keyboards that drive the cursor with real DPAD key events rather
        // than setSelection() (Fleksy does this) keep working exactly as they do today.
        return super.sendKeyEvent(event);
    }

    /* ------------------------------------------------------------------------ outgoing, to shell */

    /**
     * Emit whatever keystrokes make the shell's line equal the mirror.
     *
     * <p>Two cheap cases cover ordinary typing; anything else - an edit in the middle of the line,
     * a gesture-typed word replacing another - falls back to clearing the line and pasting it
     * whole, which is always correct.
     */
    private void pushToShell() {
        if (!canWriteToShell()) return;

        String shell = mPendingLine;
        int shellCursor = mPendingCursor;
        String target = mText.toString();

        // Where the shell's caret will sit once the keystrokes below have landed. Tracking this
        // rather than assuming end-of-line is what makes a bare cursor move emit the right number
        // of arrows instead of walking from the wrong origin.
        String caretText = target;
        int caretAfter;
        if (target.equals(shell)) {
            caretText = shell;
            caretAfter = shellCursor;
        } else {
            boolean caretAtEnd = shellCursor == shell.length();
            if (caretAtEnd && target.startsWith(shell)
                && isPlainText(target.substring(shell.length()))) {
                // Typing, or a gesture-typed word landing at the end of the line.
                mView.sendShellLineBytes(target.substring(shell.length()));
            } else if (caretAtEnd && shell.startsWith(target)) {
                // Backspacing from the end. One DEL per code point, not per UTF-16 unit: on
                // "ab<emoji>" a single backspace counted in units sends two DELs and takes the
                // emoji and the "b" with it.
                mView.sendShellLineBytes(
                    repeat(DEL, Character.codePointCount(shell, target.length(), shell.length())));
            } else {
                // General case: an edit in the middle, or a word swapped for another. Clearing via
                // our own bound sequence rather than Ctrl-A/Ctrl-K stays exact for multi-line
                // buffers and leaves the kill ring alone, and bracketed paste into a known-empty
                // line cannot trip fish's paste-time quoting of ' and \.
                mView.sendShellLineBytes(TerminalView.SHELL_LINE_CLEAR);
                if (!target.isEmpty()) {
                    mView.sendShellLineBytes(BRACKETED_PASTE_START + target + BRACKETED_PASTE_END);
                }
            }
            caretAfter = target.length();
        }
        mView.sendShellLineBytes(arrowsBetween(caretText, caretAfter, mCursor));
        mPendingLine = target;
        mPendingCursor = mCursor;
        mView.scheduleShellLinePoll();
    }

    /** Whether text can be sent as raw keystrokes without hitting a key binding. */
    private static boolean isPlainText(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < 0x20 || s.charAt(i) == 0x7f) return false;
        }
        return true;
    }

    /**
     * Arrow keys to walk the shell's caret from one offset to another within {@code text}.
     *
     * <p>Counted in code points, because that is what the shell moves by. Java indexes UTF-16, so
     * on a line containing an emoji anywhere before the caret a count of units is one too many per
     * astral character, and the caret lands somewhere the user did not tap - after which every
     * edit is applied at the wrong offset.
     */
    private static String arrowsBetween(CharSequence text, int fromOffset, int toOffset) {
        if (fromOffset == toOffset) return "";
        int lo = Math.min(fromOffset, toOffset);
        int hi = Math.max(fromOffset, toOffset);
        int steps = Character.codePointCount(text, lo, hi);
        return repeat(toOffset > fromOffset ? CURSOR_RIGHT : CURSOR_LEFT, steps);
    }

    private static String repeat(String s, int count) {
        if (count <= 0) return "";
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) sb.append(s);
        return sb.toString();
    }

    /** State as the IME would see it, for the log line. */
    private String describe() {
        return "| text=\"" + mText + "\" cursor=" + mCursor
            + " composing=[" + mComposingStart + "," + mComposingEnd + "]";
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
