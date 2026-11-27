import dev.owornate.shared.PublicHideState;

/** Pure state policy: no Android APIs, all deadlines use elapsed realtime. */
public final class GuardPolicy {
    public static final long OFF_DELAY = 30000;

    public int wrist = -1;
    public boolean powered;
    public boolean sleepMode;
    public boolean sleeping;
    public boolean hidden;
    public boolean manualPaused;
    public long offSince = -1;

    public void wrist(int value, long now) {
        if (value != 0 && value != 1) {
            wrist = -1;
            offSince = -1;
            return;
        }
        if (value != wrist) offSince = value == 0 ? now : -1;
        if (wrist == 0 && value == 1) manualPaused = false;
        wrist = value;
    }

    public void pauseManually() {
        manualPaused = true;
    }

    /** UNKNOWN retains the current provider hold; only explicit states change it. */
    public boolean applyHideState(PublicHideState.State state) {
        if (state == PublicHideState.State.HIDDEN) {
            hidden = true;
        } else if (state == PublicHideState.State.SHOWN || state == PublicHideState.State.UNAVAILABLE) {
            hidden = false;
        }
        return hidden;
    }

    public boolean explicitResume() {
        if (hidden || powered || sleepMode || sleeping) return false;
        manualPaused = false;
        return true;
    }

    public String reason(long now) {
        if (hidden) return "watchhide";
        if (powered) return "power-connected";
        if (sleepMode) return "sleep-mode";
        if (sleeping) return "mcu-sleeping";
        if (manualPaused) return "manual-pause";
        if (wrist == 0 && offSince >= 0 && now - offSince >= OFF_DELAY) return "off-wrist";
        return "";
    }

    public boolean mayResume(long now) {
        return wrist == 1 && reason(now).isEmpty();
    }
}
