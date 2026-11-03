import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import dev.owornate.shared.PublicHideState;

/**
 * Pure-Java assertion tests for ../src/GuardPolicy.java.
 * No Android APIs, no ADB. Compile GuardPolicy.java together with this file and run main().
 */
public final class GuardPolicyTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String name) {
        if (cond) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(Object actual, Object expected, String name) {
        check(expected.equals(actual), name + " (expected=" + expected + " actual=" + actual + ")");
    }

    public static void main(String[] args) throws Exception {
        offWristBoundary();
        repeatedOffDoesNotReset();
        wearBackCancels();
        chargeOrSleepBlocksResume();
        unknownWristNoAutoResume();
        screenOffNotAnInput();
        hiddenOutranksAll();
        unhideReappliesOriginalBlockers();
        repeatedHiddenTogglesKeepOffSince();
        manualPausePersistsAcrossReadings();
        rewearClearsManualPause();
        explicitResumeRespectsHardBlockers();
        manualPauseReasonPriority();
        publicHideTransitions();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed != 0) {
            System.exit(1);
        }
    }

    /** 1. Off-wrist only blocks at/after the exact 30s deadline. */
    private static void offWristBoundary() {
        eq(GuardPolicy.OFF_DELAY, 30000L, "OFF_DELAY==30000");
        GuardPolicy p = new GuardPolicy();
        long t0 = 1_000_000L;
        p.wrist(0, t0);
        eq(p.reason(t0), "", "boundary: just off, not expired");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY - 1), "", "boundary: 29999ms, not expired");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "off-wrist", "boundary: exactly 30000ms, expired");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY + 1), "off-wrist", "boundary: 30001ms, expired");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY), "boundary: mayResume false at deadline");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY - 1), "boundary: mayResume false before deadline");
    }

    /** 2. Repeated wrist-off events must not restart the countdown. */
    private static void repeatedOffDoesNotReset() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 5_000_000L;
        p.wrist(0, t0);
        eq(p.offSince, t0, "repeat-off: offSince stamped on first off");
        p.wrist(0, t0 + 10_000L);
        eq(p.offSince, t0, "repeat-off: second off keeps original stamp");
        long t2 = t0 + 25_000L;
        p.wrist(0, t2);
        eq(p.offSince, t0, "repeat-off: third off keeps original stamp");
        eq(p.reason(t2), "", "repeat-off: still not expired at 25s");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "off-wrist", "repeat-off: deadline counts from first off");
    }

    /** 3. Wearing the watch back cancels the pending countdown. */
    private static void wearBackCancels() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 9_000_000L;
        p.wrist(0, t0);
        p.wrist(1, t0 + 5_000L);
        eq(p.wrist, 1, "wear-back: wrist==1");
        eq(p.offSince, -1L, "wear-back: offSince reset to -1");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY * 2), "", "wear-back: no off-wrist reason later");
        check(p.mayResume(t0 + GuardPolicy.OFF_DELAY), "wear-back: mayResume true");
    }

    /** 4. Charge / sleep-mode / MCU-sleeping each block resume (OR semantics). */
    private static void chargeOrSleepBlocksResume() {
        GuardPolicy charging = new GuardPolicy();
        charging.wrist(1, 0L);
        charging.powered = true;
        eq(charging.reason(0L), "power-connected", "block: power reason");
        check(!charging.mayResume(0L), "block: charging blocks resume");

        GuardPolicy zenMode = new GuardPolicy();
        zenMode.wrist(1, 0L);
        zenMode.sleepMode = true;
        eq(zenMode.reason(0L), "sleep-mode", "block: sleep-mode reason");
        check(!zenMode.mayResume(0L), "block: sleep-mode blocks resume");

        GuardPolicy mcuSleep = new GuardPolicy();
        mcuSleep.wrist(1, 0L);
        mcuSleep.sleeping = true;
        eq(mcuSleep.reason(0L), "mcu-sleeping", "block: mcu-sleeping reason");
        check(!mcuSleep.mayResume(0L), "block: sleeping blocks resume");

        // Reason priority: powered > sleepMode > sleeping > off-wrist.
        GuardPolicy all = new GuardPolicy();
        all.wrist(0, 0L);
        all.powered = true;
        all.sleepMode = true;
        all.sleeping = true;
        eq(all.reason(GuardPolicy.OFF_DELAY), "power-connected", "block: priority powered first");
        all.powered = false;
        eq(all.reason(GuardPolicy.OFF_DELAY), "sleep-mode", "block: priority sleepMode second");
        all.sleepMode = false;
        eq(all.reason(GuardPolicy.OFF_DELAY), "mcu-sleeping", "block: priority sleeping third");
        all.sleeping = false;
        eq(all.reason(GuardPolicy.OFF_DELAY), "off-wrist", "block: priority off-wrist last");
        all.wrist(1, GuardPolicy.OFF_DELAY);
        check(all.mayResume(GuardPolicy.OFF_DELAY), "block: all blockers cleared, worn resumes");
    }

    /** 5. An unknown wrist reading never resumes and drops any pending countdown. */
    private static void unknownWristNoAutoResume() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 7_000_000L;
        p.wrist(1, t0);
        p.wrist(7, t0 + 1_000L);
        eq(p.wrist, -1, "unknown: wrist==-1");
        eq(p.offSince, -1L, "unknown: offSince==-1");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY * 3), "", "unknown: no off-wrist reason");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY * 3), "unknown: mayResume stays false");

        GuardPolicy q = new GuardPolicy();
        q.wrist(0, t0);
        q.wrist(-5, t0 + 2_000L);
        eq(q.wrist, -1, "unknown: clears pending off wrist");
        eq(q.offSince, -1L, "unknown: clears pending offSince");
        check(!q.mayResume(t0 + GuardPolicy.OFF_DELAY * 3), "unknown: no auto resume after unknown");
    }

    /** 6. Screen-off is not a policy input: no screen state, and re-check is idempotent. */
    private static void screenOffNotAnInput() throws Exception {
        for (Field f : GuardPolicy.class.getDeclaredFields()) {
            check(f.getName().toLowerCase().indexOf("screen") < 0,
                    "screen-off: no field resembles screen (" + f.getName() + ")");
        }
        for (Method m : GuardPolicy.class.getDeclaredMethods()) {
            check(m.getName().toLowerCase().indexOf("screen") < 0,
                    "screen-off: no method resembles screen (" + m.getName() + ")");
        }
        Set<String> inputs = new LinkedHashSet<>();
        for (Field f : GuardPolicy.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && !Modifier.isFinal(f.getModifiers())) {
                inputs.add(f.getName());
            }
        }
        Set<String> expected = new LinkedHashSet<>(
                Arrays.asList("wrist", "powered", "sleepMode", "sleeping", "hidden", "manualPaused", "offSince"));
        eq(inputs, expected, "screen-off: policy inputs are exactly " + expected);

        GuardPolicy p = new GuardPolicy();
        p.wrist(0, 0L);
        String first = p.reason(GuardPolicy.OFF_DELAY);
        String again = p.reason(GuardPolicy.OFF_DELAY);
        eq(again, first, "screen-off: repeated evaluation at same instant is idempotent");
    }

    /** 7. Hidden outranks charging, sleep-mode, MCU-sleeping and off-wrist. */
    private static void hiddenOutranksAll() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 11_000_000L;
        p.wrist(0, t0);
        p.powered = true;
        p.sleepMode = true;
        p.sleeping = true;
        p.hidden = true;
        eq(p.reason(t0), "watchhide", "hidden: reason beats power-connected");
        p.powered = false;
        eq(p.reason(t0), "watchhide", "hidden: reason beats sleep-mode");
        p.sleepMode = false;
        eq(p.reason(t0), "watchhide", "hidden: reason beats mcu-sleeping");
        p.sleeping = false;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "watchhide", "hidden: reason beats off-wrist");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY), "hidden: off-wrist hidden cannot resume");
        p.wrist(1, t0 + GuardPolicy.OFF_DELAY);
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "watchhide", "hidden: worn hidden still watchhide");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY), "hidden: worn hidden cannot resume");

        // A clean worn state resumes only while hidden is false.
        GuardPolicy clean = new GuardPolicy();
        clean.wrist(1, t0);
        check(clean.mayResume(t0), "hidden: unhidden clean state resumes");
        clean.hidden = true;
        check(!clean.mayResume(t0), "hidden: same state stops resuming once hidden");
    }

    /** 8. Clearing hidden restores the original blockers; nothing is masked or lost. */
    private static void unhideReappliesOriginalBlockers() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 13_000_000L;
        p.wrist(1, t0);
        p.hidden = true;
        check(!p.mayResume(t0), "unhide: worn hidden cannot resume");
        p.hidden = false;
        eq(p.reason(t0), "", "unhide: clean state has no reason");
        check(p.mayResume(t0), "unhide: worn resume restored");

        GuardPolicy q = new GuardPolicy();
        long t1 = 17_000_000L;
        q.wrist(0, t1);
        q.hidden = true;
        eq(q.offSince, t1, "unhide: offSince stamped while hidden");
        q.hidden = false;
        eq(q.reason(t1 + GuardPolicy.OFF_DELAY - 1), "", "unhide: countdown pending at 29999ms");
        eq(q.reason(t1 + GuardPolicy.OFF_DELAY), "off-wrist", "unhide: off-wrist deadline re-applies");
        check(!q.mayResume(t1 + GuardPolicy.OFF_DELAY), "unhide: expired off-wrist blocks resume again");

        GuardPolicy r = new GuardPolicy();
        r.wrist(1, t1);
        r.powered = true;
        r.hidden = true;
        eq(r.reason(t1), "watchhide", "unhide: hidden masks charging blocker");
        r.hidden = false;
        eq(r.reason(t1), "power-connected", "unhide: charging blocker restored");
        check(!r.mayResume(t1), "unhide: charging still blocks resume");
    }

    /** 9. Repeated hidden toggles never touch the off-wrist countdown. */
    private static void repeatedHiddenTogglesKeepOffSince() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 19_000_000L;
        p.wrist(0, t0);
        eq(p.offSince, t0, "hidden-toggle: offSince stamped before hiding");
        p.hidden = true;
        eq(p.offSince, t0, "hidden-toggle: hiding keeps offSince");
        p.hidden = false;
        p.hidden = true;
        eq(p.offSince, t0, "hidden-toggle: repeated toggles keep offSince");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "watchhide", "hidden-toggle: still hidden, watchhide wins");
        p.hidden = false;
        eq(p.offSince, t0, "hidden-toggle: offSince survives unhide");
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "off-wrist", "hidden-toggle: original deadline still applies");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY), "hidden-toggle: unworn still cannot resume");
    }

    /** 10. Manual pause defaults off, reports its reason, and survives non-re-wear inputs. */
    private static void manualPausePersistsAcrossReadings() {
        GuardPolicy fresh = new GuardPolicy();
        check(!fresh.manualPaused, "manual-pause: flag defaults false");
        eq(fresh.reason(0L), "", "manual-pause: default has no reason");

        GuardPolicy p = new GuardPolicy();
        long t0 = 23_000_000L;
        p.wrist(1, t0);
        p.pauseManually();
        check(p.manualPaused, "manual-pause: pauseManually sets flag");
        eq(p.reason(t0), "manual-pause", "manual-pause: reason reports manual-pause");
        check(!p.mayResume(t0), "manual-pause: blocks resume while worn");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY * 10), "manual-pause: still blocks as time advances");
        check(p.manualPaused, "manual-pause: ordinary time advance does not clear pause");

        p.wrist(1, t0 + 1_000L);
        check(p.manualPaused, "manual-pause: repeated worn reading keeps pause");
        p.wrist(1, t0 + 2_000L);
        check(p.manualPaused, "manual-pause: second repeated worn reading keeps pause");

        p.wrist(7, t0 + 3_000L);
        eq(p.wrist, -1, "manual-pause: unknown drops wrist to -1");
        check(p.manualPaused, "manual-pause: unknown reading keeps pause");
        p.wrist(1, t0 + 4_000L);
        check(p.manualPaused, "manual-pause: unknown->worn keeps pause");
        check(!p.mayResume(t0 + 4_000L), "manual-pause: unknown->worn still cannot resume");
    }

    /** 11. Only a real off-wrist -> worn transition clears the manual pause. */
    private static void rewearClearsManualPause() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 29_000_000L;
        p.wrist(1, t0);
        p.pauseManually();
        p.wrist(0, t0 + 1_000L);
        check(p.manualPaused, "rewear: going off-wrist alone does not clear pause");
        p.wrist(1, t0 + 2_000L);
        check(!p.manualPaused, "rewear: off->worn clears pause");
        eq(p.reason(t0 + 2_000L), "", "rewear: clean worn state after rewear");
        check(p.mayResume(t0 + 2_000L), "rewear: worn resumes after rewear");

        GuardPolicy q = new GuardPolicy();
        long t1 = 31_000_000L;
        q.powered = true;
        q.wrist(0, t1);
        q.pauseManually();
        q.wrist(1, t1 + 1_000L);
        check(!q.manualPaused, "rewear: pause cleared on off->worn");
        eq(q.reason(t1 + 1_000L), "power-connected", "rewear: hard blocker still reported");
        check(!q.mayResume(t1 + 1_000L), "rewear: hard blocker still blocks resume");
    }

    /** 12. explicitResume refuses while any hard blocker is set and keeps the pause. */
    private static void explicitResumeRespectsHardBlockers() {
        GuardPolicy h = new GuardPolicy();
        h.wrist(1, 0L);
        h.pauseManually();
        h.hidden = true;
        check(!h.explicitResume(), "explicit-resume: rejected while hidden");
        check(h.manualPaused, "explicit-resume: pause kept while hidden");

        GuardPolicy p = new GuardPolicy();
        p.wrist(1, 0L);
        p.pauseManually();
        p.powered = true;
        check(!p.explicitResume(), "explicit-resume: rejected while powered");
        check(p.manualPaused, "explicit-resume: pause kept while powered");

        GuardPolicy s = new GuardPolicy();
        s.wrist(1, 0L);
        s.pauseManually();
        s.sleepMode = true;
        check(!s.explicitResume(), "explicit-resume: rejected while sleepMode");
        check(s.manualPaused, "explicit-resume: pause kept while sleepMode");

        GuardPolicy m = new GuardPolicy();
        m.wrist(1, 0L);
        m.pauseManually();
        m.sleeping = true;
        check(!m.explicitResume(), "explicit-resume: rejected while sleeping");
        check(m.manualPaused, "explicit-resume: pause kept while sleeping");

        GuardPolicy ok = new GuardPolicy();
        ok.wrist(1, 0L);
        ok.pauseManually();
        check(ok.explicitResume(), "explicit-resume: allowed with no hard blocker");
        check(!ok.manualPaused, "explicit-resume: clears pause when allowed");
        eq(ok.reason(0L), "", "explicit-resume: manual-pause reason gone once cleared");
        check(ok.mayResume(0L), "explicit-resume: worn clean state resumes");

        GuardPolicy off = new GuardPolicy();
        long t2 = 37_000_000L;
        off.wrist(0, t2);
        off.pauseManually();
        check(off.explicitResume(), "explicit-resume: wrist state is not a hard blocker");
        check(!off.manualPaused, "explicit-resume: clears pause despite off-wrist");
        eq(off.reason(t2 + GuardPolicy.OFF_DELAY), "off-wrist", "explicit-resume: off-wrist reason remains");
        check(!off.mayResume(t2 + GuardPolicy.OFF_DELAY), "explicit-resume: off-wrist still blocks resume");
    }

    /** 13. manual-pause sits after the four hard blockers and before off-wrist. */
    private static void manualPauseReasonPriority() {
        GuardPolicy p = new GuardPolicy();
        long t0 = 41_000_000L;
        p.wrist(0, t0);
        p.manualPaused = true;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "manual-pause", "priority: manual-pause beats off-wrist");
        check(!p.mayResume(t0 + GuardPolicy.OFF_DELAY), "priority: manual-pause blocks resume");

        p.hidden = true;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "watchhide", "priority: hidden beats manual-pause");
        p.hidden = false;
        p.powered = true;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "power-connected", "priority: powered beats manual-pause");
        p.powered = false;
        p.sleepMode = true;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "sleep-mode", "priority: sleepMode beats manual-pause");
        p.sleepMode = false;
        p.sleeping = true;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "mcu-sleeping", "priority: sleeping beats manual-pause");
        p.sleeping = false;
        eq(p.reason(t0 + GuardPolicy.OFF_DELAY), "manual-pause", "priority: manual-pause restored last");
    }

    /** 14. UNKNOWN preserves the provider hold; only explicit states change it. */
    private static void publicHideTransitions() {
        GuardPolicy p = new GuardPolicy();
        p.wrist(1, 0L);
        check(!p.applyHideState(PublicHideState.State.UNKNOWN), "public-hide: initial unknown adds no hold");
        check(p.mayResume(0L), "public-hide: initial unknown does not block a clean worn guard");
        check(p.applyHideState(PublicHideState.State.HIDDEN), "public-hide: hidden establishes hold");
        check(!p.mayResume(0L), "public-hide: hidden blocks resume");
        check(p.applyHideState(PublicHideState.State.UNKNOWN), "public-hide: transient unknown retains hold");
        eq(p.reason(0L), "watchhide", "public-hide: retained hold keeps watchhide reason");
        check(!p.applyHideState(PublicHideState.State.SHOWN), "public-hide: shown releases hold");
        check(p.mayResume(0L), "public-hide: shown restores clean worn resume");
        p.applyHideState(PublicHideState.State.HIDDEN);
        check(!p.applyHideState(PublicHideState.State.UNAVAILABLE), "public-hide: unavailable releases hold");
        check(p.mayResume(0L), "public-hide: unavailable restores clean worn resume");
        p.pauseManually();
        p.applyHideState(PublicHideState.State.SHOWN);
        eq(p.reason(0L), "manual-pause", "public-hide: shown does not clear manual pause");
        p.powered = true;
        eq(p.reason(0L), "power-connected", "public-hide: charging still wins after shown");
    }
}
