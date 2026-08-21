package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The rules that decide whether the terminal believes the shell, tested against the failures that
 * produced them. Every case here corresponds to something that was observed going wrong on a
 * device or found in review, not to a hypothetical.
 */
public class ShellLineMirrorStateTest {

    private ShellLineMirrorState newStateAtPrompt() {
        ShellLineMirrorState state = new ShellLineMirrorState();
        state.beginPromptIfNew(1);
        return state;
    }

    @Test
    public void freshPromptReportIsAdopted() {
        // Both sides start a prompt at id 0, so the shell's unsolicited prompt report is believed
        // without a query having been sent.
        ShellLineMirrorState state = newStateAtPrompt();
        assertTrue(state.shouldAdoptReport(0));
        assertTrue(state.isTrusted());
    }

    @Test
    public void promptResetSurvivesBatchedMarks() {
        // The regression: a command's end mark, its output and the next prompt's report can all
        // arrive in one pty read, so nothing observes the mirror going invalid and back. Keying the
        // reset off the prompt counter still resets, and the fresh id-0 report is adopted.
        ShellLineMirrorState state = newStateAtPrompt();
        for (int i = 0; i < 5; i++) state.nextQueryId();
        assertEquals(5, state.queryId());

        assertTrue("a new prompt generation must reset", state.beginPromptIfNew(2));
        assertEquals(0, state.queryId());
        assertTrue("the new prompt's report must be adopted, not rejected as stale",
            state.shouldAdoptReport(0));
    }

    @Test
    public void sameGenerationDoesNotReset() {
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        assertFalse(state.beginPromptIfNew(1));
        assertEquals(1, state.queryId());
    }

    @Test
    public void replyToAnEarlierQueryIsRejected() {
        // The duplication bug: a reply to query N-1 arriving after query N was sent describes the
        // line before keystrokes that have since gone out. Adopting it rolls the mirror back and
        // the next edit re-sends everything since.
        ShellLineMirrorState state = newStateAtPrompt();
        int first = state.nextQueryId();
        int second = state.nextQueryId();
        assertFalse("a reply to the previous query must be rejected", state.shouldAdoptReport(first));
        assertTrue(state.shouldAdoptReport(second));
    }

    @Test
    public void reportIsRejectedWhileWritesAreInFlight() {
        ShellLineMirrorState state = newStateAtPrompt();
        int id = state.nextQueryId();
        state.noteWrite();
        assertFalse("writes went out after the query, so its reply is already out of date",
            state.shouldAdoptReport(id));
    }

    @Test
    public void writeFlagIsClearedByTheNextQuery() {
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        state.noteWrite();
        int id = state.nextQueryId();
        assertTrue("the new query follows the write into the pty, so its reply covers it",
            state.shouldAdoptReport(id));
    }

    @Test
    public void unansweredQueryWithdrawsTrust() {
        // bash during CTRL-R, fish inside its history pager, or a reply too long for the
        // terminal's OSC limit. The mirror must stop being believed rather than freeze silently.
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        assertTrue(state.isQueryOutstanding());
        state.noteQueryTimedOut();
        assertFalse("a shell that stopped answering must not be trusted", state.isTrusted());
    }

    @Test
    public void trustIsRegainedWhenTheShellAnswersAgain() {
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        state.noteQueryTimedOut();
        assertFalse(state.isTrusted());

        int id = state.nextQueryId();
        assertTrue(state.shouldAdoptReport(id));
        assertTrue("answering again restores trust", state.isTrusted());
    }

    @Test
    public void trustIsRegainedAtTheNextPrompt() {
        // Leaving a search prompt does not itself produce a reply; the next prompt must recover.
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        state.noteQueryTimedOut();
        assertFalse(state.isTrusted());

        state.beginPromptIfNew(2);
        assertTrue(state.isTrusted());
    }

    @Test
    public void timeoutWithNoQueryOutstandingIsIgnored() {
        // A timeout callback can outlive the reply that satisfied it.
        ShellLineMirrorState state = newStateAtPrompt();
        int id = state.nextQueryId();
        assertTrue(state.shouldAdoptReport(id));
        state.noteQueryTimedOut();
        assertTrue("a late timeout must not withdraw trust the reply already established",
            state.isTrusted());
    }

    @Test
    public void queryIdsWrapWithoutColliding() {
        ShellLineMirrorState state = newStateAtPrompt();
        int previous = -1;
        for (int i = 0; i < ShellLineMirrorState.POLL_ID_COUNT * 3; i++) {
            int id = state.nextQueryId();
            assertTrue(id >= 0 && id < ShellLineMirrorState.POLL_ID_COUNT);
            assertTrue("consecutive queries must be distinguishable", id != previous);
            previous = id;
        }
    }

    @Test
    public void resetLeavesNothingTrusted() {
        // Attaching a different session must not leave a mirror armed at the old shell's line.
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        state.reset();
        assertFalse(state.isTrusted());
        assertFalse(state.isQueryOutstanding());
        assertTrue("a reset state must accept the next prompt", state.beginPromptIfNew(1));
    }

    @Test
    public void staleTimeoutDoesNotSurviveAPrompt() {
        ShellLineMirrorState state = newStateAtPrompt();
        state.nextQueryId();
        state.beginPromptIfNew(2);
        assertFalse("the outstanding query belonged to the previous prompt",
            state.isQueryOutstanding());
        state.noteQueryTimedOut();
        assertTrue("so its timeout must not withdraw trust at the new prompt", state.isTrusted());
    }
}
