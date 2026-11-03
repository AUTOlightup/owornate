/**
 * Pure-Java joint regression for ../src/SleepState.java + ../src/GuardPolicy.java.
 * No Android APIs, no ADB, no JUnit. Compile SleepState.java, GuardPolicy.java and this
 * file together and run main(); any failing assertion exits 1 and prints a summary.
 *
 * SleepState contract under test (default package):
 *   public boolean asleep, known, modeKnown;  public String source="unknown";  public long updatedAt=-1;
 *   boolean observeMcu(int value, long now)
 *       accepts only 0/1; unknown returns false and changes no known state.
 *   boolean observeMode(boolean sleepMode, long now)
 *       records modeKnown=true and the current mode; on a real true->false edge it clears the
 *       sleeping cache and returns whether it cleared. Even when asleep was already false the
 *       edge still records known=true/source="sleep-mode-exit"/updatedAt.
 *   void modeUnknown()
 *       drops modeKnown; awake() is then refused until a fresh mode value arrives.
 *   boolean awake(String event, long now)
 *       only when modeKnown && mode==false; clears the cache and records
 *       known=true/source=event/updatedAt, even if asleep was already false;
 *       returns (previous asleep && cleared).
 */
public final class SleepStateTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String name) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(Object actual, Object expected, String name) {
        check(expected.equals(actual), name + " (expected=" + expected + " actual=" + actual + ")");
    }
    private static void lng(long actual, long expected, String name) {
        check(actual == expected, name + " (expected=" + expected + " actual=" + actual + ")");
    }

    public static void main(String[] args) {
        defaults();
        nightModeEdgeClearsCacheAndResumes();
        modeAlreadyFalseNeedsAwake();
        modeExitRecordsEvenWhenNothingToClear();
        explicitUserOpenClearsOldSleep();
        rewearIsAwake();
        modeTrueBlocksBothRecoveries();
        unknownModeCannotClear();
        modeUnknownBlocksAwakeUntilModeKnown();
        unknownMcuIgnored();
        newMcuSleepCanPauseAgain();
        awakeRecordsEvenWhenAlreadyAwake();
        guardHardBlockersAndManualPausePersist();
        screenOrContextSyncRechecksModeOnly();
        startupModeFalseIsNotExitEdge();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed != 0) System.exit(1);
    }

    /* 1. Fresh defaults match the documented fields exactly. */
    private static void defaults() {
        SleepState s = new SleepState();
        check(!s.asleep, "defaults: asleep=false");
        check(!s.known, "defaults: known=false");
        check(!s.modeKnown, "defaults: modeKnown=false");
        eq(s.source, "unknown", "defaults: source=unknown");
        lng(s.updatedAt, -1L, "defaults: updatedAt=-1");
    }

    /* 2. Night MCU1 caches sleep; the mode true->false edge clears it and resume returns. */
    private static void nightModeEdgeClearsCacheAndResumes() {
        long t0 = 1_000_000L;
        SleepState s = new SleepState();
        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0);

        s.observeMode(true, t0);
        check(s.observeMcu(1, t0 + 1000L), "night: MCU1 accepted");
        check(s.asleep, "night: asleep cached after MCU1");
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 1000L), "night: mcu-sleeping blocks resume");

        long t1 = t0 + 8L * 3600_000L;
        check(s.observeMode(false, t1), "night: mode true->false clears the cache");
        check(!s.asleep, "night: cache cleared after the edge");
        g.sleeping = s.asleep;
        check(g.mayResume(t1), "night: mayResume restored after the mode edge");
    }

    /* 3. If the mode was already false, MCU1 sleeps and only an explicit wake clears it. */
    private static void modeAlreadyFalseNeedsAwake() {
        long t0 = 2_000_000L;
        SleepState s = new SleepState();
        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0);

        s.observeMode(false, t0);
        check(s.observeMcu(1, t0 + 1000L), "modefalse: MCU1 accepted");
        check(s.asleep, "modefalse: asleep cached");
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 1000L), "modefalse: mcu-sleeping blocks resume");

        check(!s.observeMode(false, t0 + 2000L), "modefalse: repeated false is not an edge");
        check(!s.observeMode(false, t0 + 3000L), "modefalse: ordinary recheck is not an edge");
        check(s.asleep, "modefalse: ordinary recheck does not clear");
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 3000L), "modefalse: still blocked while asleep");

        check(s.awake("user-open", t0 + 4000L), "modefalse: explicit awake clears the old cache");
        check(!s.asleep, "modefalse: cache cleared by awake");
        g.sleeping = s.asleep;
        check(g.mayResume(t0 + 4000L), "modefalse: mayResume after explicit awake");
    }

    /* 4. A real mode true->false edge records the exit even when there was no sleep to clear. */
    private static void modeExitRecordsEvenWhenNothingToClear() {
        long t0 = 2_500_000L;
        SleepState s = new SleepState();
        s.observeMode(true, t0);
        check(!s.asleep, "mode-exit: no sleep cached yet");

        check(!s.observeMode(false, t0 + 1L), "mode-exit: returns false when there was nothing to clear");
        check(!s.asleep, "mode-exit: still awake");
        check(s.known, "mode-exit: known=true recorded on the real edge");
        eq(s.source, "sleep-mode-exit", "mode-exit: source recorded on the real edge");
        lng(s.updatedAt, t0 + 1L, "mode-exit: updatedAt recorded on the real edge");

        // A repeat false is not an edge: it must not record anything.
        SleepState r = new SleepState();
        r.observeMode(false, t0);
        r.observeMcu(1, t0 + 1L);
        long before = r.updatedAt;
        check(!r.observeMode(false, t0 + 2L), "mode-exit: repeated false returns false");
        check(r.asleep, "mode-exit: repeated false leaves the cache");
        lng(r.updatedAt, before, "mode-exit: repeated false does not touch updatedAt");
    }

    /* 5. An explicit user-open clears a stale sleep cache and records the event. */
    private static void explicitUserOpenClearsOldSleep() {
        long t0 = 3_000_000L;
        SleepState s = new SleepState();
        s.observeMode(false, t0);
        s.observeMcu(1, t0 + 1L);
        check(s.asleep, "user-open: stale sleep cached");

        check(s.awake("user-open", t0 + 2L), "user-open: awake returns true and clears");
        check(!s.asleep, "user-open: asleep cleared");
        check(s.known, "user-open: known=true recorded");
        eq(s.source, "user-open", "user-open: source recorded");
        lng(s.updatedAt, t0 + 2L, "user-open: updatedAt recorded");
    }

    /* 6. A real rewear uses the same awake() path to drop a stale sleep. */
    private static void rewearIsAwake() {
        long t0 = 3_500_000L;
        SleepState s = new SleepState();
        GuardPolicy g = new GuardPolicy();
        s.observeMode(false, t0);
        s.observeMcu(1, t0 + 1L);
        g.wrist(1, t0 + 2L);
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 2L), "rewear: blocked before the wake");

        check(s.awake("rewear", t0 + 3L), "rewear: awake clears the stale cache");
        g.sleeping = s.asleep;
        eq(s.source, "rewear", "rewear: source recorded");
        check(g.mayResume(t0 + 3L), "rewear: mayResume after the real rewear");
    }

    /* 7. While the vendor mode is true, neither recovery path may clear the cache. */
    private static void modeTrueBlocksBothRecoveries() {
        long t0 = 4_000_000L;
        SleepState s = new SleepState();
        s.observeMode(true, t0);
        s.observeMcu(1, t0 + 1L);
        check(s.asleep, "mode-true: asleep cached");

        check(!s.observeMode(true, t0 + 2L), "mode-true: staying true is not an edge");
        check(s.asleep, "mode-true: mode recheck cannot clear");
        check(!s.awake("user-open", t0 + 3L), "mode-true: awake rejected");
        check(!s.awake("rewear", t0 + 4L), "mode-true: awake rejected again");
        check(s.asleep, "mode-true: cache survives both recovery attempts");
    }

    /* 8. With the mode unknown there is no edge and awake() is refused. */
    private static void unknownModeCannotClear() {
        long t0 = 5_000_000L;
        SleepState s = new SleepState();
        check(s.observeMcu(1, t0), "unknown-mode: MCU1 accepted while mode unknown");
        check(s.asleep, "unknown-mode: asleep cached");
        check(!s.awake("user-open", t0 + 1L), "unknown-mode: awake refused");
        check(s.asleep, "unknown-mode: cache survives awake");

        check(!s.observeMode(false, t0 + 2L), "unknown-mode: first known false is not an edge");
        check(s.asleep, "unknown-mode: no clear without a prior known true");
    }

    /* 9. modeUnknown() drops modeKnown; awake stays refused until a fresh mode value. */
    private static void modeUnknownBlocksAwakeUntilModeKnown() {
        long t0 = 5_500_000L;
        SleepState s = new SleepState();
        s.observeMode(false, t0);
        check(s.modeKnown, "mode-unknown: modeKnown true after observeMode");
        check(s.observeMcu(1, t0 + 1L), "mode-unknown: MCU1 accepted");
        check(s.asleep, "mode-unknown: asleep cached");

        s.modeUnknown();
        check(!s.modeKnown, "mode-unknown: modeKnown cleared");
        check(!s.awake("user-open", t0 + 2L), "mode-unknown: awake refused while mode unknown");
        check(s.asleep, "mode-unknown: cache survives the refused awake");
        check(!s.awake("rewear", t0 + 3L), "mode-unknown: refused for every wake source");
        check(s.asleep, "mode-unknown: still sleeping");

        // Reading a fresh false re-establishes a known mode (not an edge from unknown)...
        check(!s.observeMode(false, t0 + 4L), "mode-unknown: re-read false is not an edge");
        check(s.asleep, "mode-unknown: re-read false does not clear by itself");
        // ...after which a real user-open clears.
        check(s.awake("user-open", t0 + 5L), "mode-unknown: real user-open clears once the mode is known false");
        check(!s.asleep, "mode-unknown: cache cleared by the real user-open");
        eq(s.source, "user-open", "mode-unknown: user-open source recorded");
    }

    /* 10. Unknown MCU values never wake and never start a new sleep. */
    private static void unknownMcuIgnored() {
        long t0 = 6_000_000L;
        SleepState s = new SleepState();
        s.observeMode(false, t0);
        check(!s.observeMcu(-1, t0 + 1L), "unknown-mcu: -1 returns false");
        check(!s.observeMcu(2, t0 + 2L), "unknown-mcu: 2 returns false");
        check(!s.observeMcu(-1, t0 + 3L), "unknown-mcu: -1 again returns false");
        check(!s.asleep, "unknown-mcu: does not create sleep");
        eq(s.source, "unknown", "unknown-mcu: source untouched");
        lng(s.updatedAt, -1L, "unknown-mcu: updatedAt untouched");

        check(s.observeMcu(1, t0 + 4L), "unknown-mcu: a valid MCU1 still sleeps");
        check(s.asleep, "unknown-mcu: valid MCU1 sets sleep");
        check(!s.observeMcu(-1, t0 + 5L), "unknown-mcu: -1 after sleep returns false");
        check(!s.observeMcu(2, t0 + 6L), "unknown-mcu: 2 after sleep returns false");
        check(s.asleep, "unknown-mcu: existing sleep is not cleared by unknown");
    }

    /* 11. After a wake, a fresh MCU1 can pause again. */
    private static void newMcuSleepCanPauseAgain() {
        long t0 = 7_000_000L;
        SleepState s = new SleepState();
        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0);
        s.observeMode(false, t0);
        s.observeMcu(1, t0 + 1L);

        check(s.awake("user-open", t0 + 2L), "re-sleep: first awake clears");
        g.sleeping = s.asleep;
        check(g.mayResume(t0 + 2L), "re-sleep: resumed");

        check(s.observeMcu(1, t0 + 3L), "re-sleep: new MCU1 accepted");
        g.sleeping = s.asleep;
        check(s.asleep, "re-sleep: asleep again");
        check(!g.mayResume(t0 + 3L), "re-sleep: paused again by the new MCU1");
    }

    /* 12. awake() records the event even when asleep was already false, returning false. */
    private static void awakeRecordsEvenWhenAlreadyAwake() {
        long t0 = 8_000_000L;
        SleepState s = new SleepState();
        check(!s.awake("user-open", t0), "already-awake: refused while mode unknown");
        eq(s.source, "unknown", "already-awake: nothing recorded while mode unknown");

        s.observeMode(false, t0 + 1L);
        check(!s.awake("user-open", t0 + 2L), "already-awake: returns false when asleep was false");
        check(s.known, "already-awake: known=true still recorded");
        eq(s.source, "user-open", "already-awake: source still recorded");
        lng(s.updatedAt, t0 + 2L, "already-awake: updatedAt still recorded");
        check(!s.asleep, "already-awake: stays awake");
    }

    /* 13. GuardPolicy keeps its rules; charging/hidden/sleeping block and only a real 0->1 clears manual pause. */
    private static void guardHardBlockersAndManualPausePersist() {
        long t0 = 9_000_000L;
        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0);
        g.powered = true;
        eq(g.reason(t0), "power-connected", "guard: charging reason");
        check(!g.mayResume(t0), "guard: charging blocks resume");
        g.powered = false;
        g.sleeping = true;
        eq(g.reason(t0), "mcu-sleeping", "guard: sleeping reason");
        check(!g.mayResume(t0), "guard: sleeping blocks resume");
        g.sleeping = false;
        g.hidden = true;
        eq(g.reason(t0), "watchhide", "guard: hidden reason");
        check(!g.mayResume(t0), "guard: hidden blocks resume");
        g.hidden = false;
        check(g.mayResume(t0), "guard: clean worn state resumes");

        GuardPolicy m = new GuardPolicy();
        m.pauseManually();
        check(!m.mayResume(t0), "guard: manual pause blocks resume");
        m.wrist(1, t0 + 1L);
        check(m.manualPaused, "guard: unknown->1 does not clear manual pause");
        m.wrist(1, t0 + 2L);
        check(m.manualPaused, "guard: repeated 1 does not clear manual pause");
        m.wrist(0, t0 + 3L);
        check(m.manualPaused, "guard: going 1->0 does not clear manual pause");
        m.wrist(1, t0 + 4L);
        check(!m.manualPaused, "guard: a real 0->1 clears manual pause");
        check(m.mayResume(t0 + 4L), "guard: mayResume after the real rewear");
    }

    /* 14. Ordinary screen-on / context-sync only rechecks the mode; it never calls awake(). */
    private static void screenOrContextSyncRechecksModeOnly() {
        long t0 = 10_000_000L;
        SleepState s = new SleepState();
        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0);
        s.observeMode(false, t0);
        s.observeMcu(1, t0 + 1L);
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 1L), "screen: blocked while sleeping");

        check(!s.observeMode(false, t0 + 10L), "screen: a recheck is not an edge");
        check(s.asleep, "screen: the recheck leaves the cache");
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 10L), "screen: still blocked after the recheck");

        // Caller discipline is what protects us: awake() would clear, but screen/context-sync never calls it.
        SleepState witness = new SleepState();
        witness.observeMode(false, t0);
        witness.observeMcu(1, t0 + 1L);
        check(witness.awake("user-open", t0 + 10L), "screen: awake() is the only path that would clear");
    }

    /* 15. Startup mode=false is not an exit edge, yet a real user-open still recovers. */
    private static void startupModeFalseIsNotExitEdge() {
        long t0 = 11_000_000L;
        SleepState s = new SleepState();
        check(!s.observeMode(false, t0), "startup: mode=false from unknown is not an exit edge");
        check(!s.asleep, "startup: no cache created");

        s.observeMcu(1, t0 + 1L);
        check(s.asleep, "startup: stale MCU-sleep cache carried over from the night");
        check(!s.observeMode(false, t0 + 2L), "startup: another recheck is not an exit edge either");
        check(s.asleep, "startup: stale cache is not auto-cleared");

        GuardPolicy g = new GuardPolicy();
        g.wrist(1, t0 + 3L);
        g.sleeping = s.asleep;
        check(!g.mayResume(t0 + 3L), "startup: blocked until a real wake");

        check(s.awake("user-open", t0 + 4L), "startup: a real user-open recovers");
        g.sleeping = s.asleep;
        check(g.mayResume(t0 + 4L), "startup: mayResume after the real open");
    }
}
