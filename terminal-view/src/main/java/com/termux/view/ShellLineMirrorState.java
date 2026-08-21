package com.termux.view;

/**
 * Decides when the terminal may believe what the shell has told it about its line editor, and when
 * it may speak to the shell at all.
 *
 * <p>Deliberately free of Android types so it can be unit tested on the JVM. Every rule here exists
 * because getting it wrong corrupts the user's input rather than merely disabling a feature: the
 * terminal replays IME edits as keystrokes computed against what it believes the shell holds, so a
 * mirror that is silently stale produces <em>wrong</em> keystrokes.
 *
 * <p>The two hazards this arbitrates:
 *
 * <ul>
 * <li><b>Stale reports.</b> A reply describing the line before keystrokes that are still in flight
 *     would roll the mirror backwards, after which the next edit re-sends everything since. Replies
 *     therefore carry the id of the query they answer, and are only believed when that id is
 *     current and nothing has been written since that query went out.
 * <li><b>Unanswered queries.</b> A shell can stop answering while still being at a prompt - bash
 *     during CTRL-R, fish inside its history pager, or any line whose reply exceeds the terminal's
 *     OSC length limit. The mirror then freezes without anything noticing, which is the same
 *     corruption by a different route. An unanswered query withdraws trust until the shell speaks
 *     again.
 * </ul>
 */
final class ShellLineMirrorState {

    /**
     * A small rotating set is enough to tell a reply apart from its predecessor, and keeps the
     * shell side to a fixed number of key bindings - a key sequence cannot carry a parameter.
     */
    static final int POLL_ID_COUNT = 8;

    /** The prompt this state belongs to; -1 before any prompt has been seen. */
    private int mPromptGeneration = -1;
    private int mQueryId;
    private boolean mWritesSinceQuery;
    private boolean mQueryOutstanding;
    private boolean mTrusted;

    /**
     * Start over for a new prompt. Keyed off the emulator's prompt counter rather than off the
     * mirror becoming valid: the session hands the emulator a whole pty read at once, so the marks
     * ending one command and starting the next can arrive in the same batch as the next prompt's
     * report. Watching for a change in validity would see none and never reset the id, after which
     * the fresh report is rejected as stale and the mirror keeps the previous command line.
     *
     * @return whether this was actually a new prompt.
     */
    boolean beginPromptIfNew(int promptGeneration) {
        if (promptGeneration == mPromptGeneration) return false;
        mPromptGeneration = promptGeneration;
        // The shell resets its id at a prompt too, so both sides start from 0 and agree.
        mQueryId = 0;
        mWritesSinceQuery = false;
        mQueryOutstanding = false;
        mTrusted = true;
        return true;
    }

    /** Forget everything: a different session, or an emulator reset. */
    void reset() {
        mPromptGeneration = -1;
        mQueryId = 0;
        mWritesSinceQuery = false;
        mQueryOutstanding = false;
        mTrusted = false;
    }

    /** Something was written to the shell, so any reply already in flight is out of date. */
    void noteWrite() {
        mWritesSinceQuery = true;
    }

    /**
     * A query is about to be written. It goes into the pty after every byte written before it, and
     * the shell processes the pty in order, so its reply necessarily describes all of them.
     */
    int nextQueryId() {
        mQueryId = (mQueryId + 1) % POLL_ID_COUNT;
        mWritesSinceQuery = false;
        mQueryOutstanding = true;
        return mQueryId;
    }

    /** Whether a query is awaiting a reply, and so whether a timeout is meaningful. */
    boolean isQueryOutstanding() {
        return mQueryOutstanding;
    }

    /**
     * A report arrived.
     *
     * @return whether it describes the line as it is now, and may be adopted.
     */
    boolean shouldAdoptReport(int reportId) {
        if (reportId != mQueryId) return false;
        if (mWritesSinceQuery) return false;
        mQueryOutstanding = false;
        // The shell is answering again, so a mirror withdrawn by an earlier timeout is usable.
        mTrusted = true;
        return true;
    }

    /**
     * A query went unanswered for long enough that the shell is presumed not to be listening -
     * it is inside a search prompt, or its reply was too long for the terminal to accept.
     */
    void noteQueryTimedOut() {
        if (!mQueryOutstanding) return;
        mQueryOutstanding = false;
        mTrusted = false;
    }

    /**
     * Whether the mirror may be shown to the IME and edits replayed against it. False after an
     * unanswered query, until the shell answers one or a new prompt begins.
     */
    boolean isTrusted() {
        return mTrusted;
    }

    int queryId() {
        return mQueryId;
    }
}
