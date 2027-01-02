package android.util;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * JVM tests compile against Android stubs whose methods all throw. This stands
 * in for the logger, so code that logs can run, and keeps what was logged: the
 * errors, so a test can assert that a failure nobody awaited was reported, and
 * the rest, for work that announces its end nowhere else.
 */
public final class Log {
    public static final List<String> ERRORS = new CopyOnWriteArrayList<>();
    public static final List<String> INFOS = new CopyOnWriteArrayList<>();

    private Log() {}

    public static int d(String tag, String message) { return 0; }

    public static int i(String tag, String message) {
        INFOS.add(message);
        return 0;
    }

    public static int w(String tag, String message) { return 0; }

    public static int e(String tag, String message) {
        ERRORS.add(message);
        return 0;
    }

    public static int e(String tag, String message, Throwable error) { return e(tag, message); }
}
