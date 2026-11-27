/** User-sleep latch, independent of getSleepState() query enums. */
public final class SleepState {
    public boolean asleep;
    public boolean known;
    public boolean modeKnown;
    public String source = "unknown";
    public long updatedAt = -1;
    private boolean mode;
    private boolean hasModeValue;

    public boolean observeMcu(int value, long now) {
        // Only these values have been observed on A.92 event 485. A query-state
        // enum from getSleepState() is not a contract for this event's payload.
        if (value != 0 && value != 1) return false;
        record(value == 1, "mcu-485", now);
        return true;
    }

    public boolean observeMode(boolean sleepMode, long now) {
        boolean exited = hasModeValue && mode && !sleepMode;
        mode = sleepMode;
        modeKnown = true;
        hasModeValue = true;
        if (!exited) return false;
        boolean cleared = asleep;
        record(false, "sleep-mode-exit", now);
        return cleared;
    }

    public void modeUnknown() {
        modeKnown = false;
    }

    public boolean awake(String event, long now) {
        // The caller supplies a real rewear edge or QQ foreground-Activity event.
        // Screen on/off, process existence and routine sync are not wake evidence.
        if (!modeKnown || mode) return false;
        boolean cleared = asleep;
        record(false, event, now);
        return cleared;
    }

    private void record(boolean value, String origin, long now) {
        asleep = value;
        known = true;
        source = origin;
        updatedAt = now;
    }
}
