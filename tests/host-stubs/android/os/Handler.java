package android.os;

import java.util.Comparator;
import java.util.PriorityQueue;

/** Deterministic host-only scheduler; tests advance virtual time without waiting. */
public final class Handler {
    private record Task(long due, long sequence, Runnable action) {}
    private static final PriorityQueue<Task> TASKS = new PriorityQueue<>(
            Comparator.comparingLong(Task::due).thenComparingLong(Task::sequence));
    private static long sequence;

    public Handler(Looper looper) {
        if (looper == null) throw new IllegalArgumentException("Missing looper");
    }

    public boolean postDelayed(Runnable action, long delay) {
        TASKS.add(new Task(SystemClock.uptimeMillis() + Math.max(0, delay), sequence++, action));
        return true;
    }

    public static void advanceBy(long duration) {
        long target = SystemClock.uptimeMillis() + duration;
        while (!TASKS.isEmpty() && TASKS.peek().due() <= target) {
            Task task = TASKS.remove();
            SystemClock.setUptimeMillis(task.due());
            task.action().run();
        }
        SystemClock.setUptimeMillis(target);
    }

    public static void clearTasks() { TASKS.clear(); }
    public static int pendingTasks() { return TASKS.size(); }
}
