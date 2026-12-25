package android.os;

/** Host-only main-looper availability switch. */
public final class Looper {
    private static final Looper MAIN = new Looper();
    private static boolean available = true;

    public static Looper getMainLooper() { return available ? MAIN : null; }
    public static void setMainAvailable(boolean value) { available = value; }
}
