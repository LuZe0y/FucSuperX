package android.os;

/** Host-only virtual clock. Never packaged in the Android application. */
public final class SystemClock {
    private static long now = 1000;

    public static long uptimeMillis() { return now; }
    public static void setUptimeMillis(long value) { now = value; }
}
