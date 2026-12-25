package android.util;

/** Host-only logger; configuration failure paths must remain callable without Android. */
public final class Log {
    public static int i(String tag, String message) { return 0; }
    public static int w(String tag, String message) { return 0; }
    public static int w(String tag, String message, Throwable failure) { return 0; }
}
