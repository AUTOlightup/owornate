package android.os;

/** Minimal compile/test stub when running pure-JVM tests without android.jar. */
public final class Build {
    public static final String MODEL = null;
    public static final String DISPLAY = null;
    public static final String CPU_ABI = null;
    public static final String[] SUPPORTED_ABIS = new String[0];

    public static final class VERSION {
        public static final int SDK_INT = 0;

        private VERSION() {}
    }

    private Build() {}
}
