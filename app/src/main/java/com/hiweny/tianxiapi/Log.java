package com.hiweny.tianxiapi;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/** 内存环形日志，UI 只接收增量。 */
public final class Log {
    private static final int CAP = 600;
    private static final LinkedList<String> LINES = new LinkedList<>();
    private static final List<Listener> DELTA = new ArrayList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    public interface Listener {
        void onLine(String line);

        void onCleared();
    }

    public static void add(String line) {
        String stamped = FMT.format(new Date()) + "  " + line;
        try {
            android.util.Log.i("TianxiApi", stamped);
        } catch (Throwable ignore) {
        }
        List<Listener> copies;
        synchronized (LINES) {
            LINES.addLast(stamped);
            while (LINES.size() > CAP) LINES.removeFirst();
            synchronized (DELTA) {
                copies = new ArrayList<>(DELTA);
            }
        }
        for (Listener l : copies) {
            try {
                l.onLine(stamped);
            } catch (Exception ignore) {
            }
        }
    }

    public static void clear() {
        List<Listener> copies;
        synchronized (LINES) {
            LINES.clear();
            synchronized (DELTA) {
                copies = new ArrayList<>(DELTA);
            }
        }
        for (Listener l : copies) {
            try {
                l.onCleared();
            } catch (Exception ignore) {
            }
        }
    }

    public static String text() {
        StringBuilder sb = new StringBuilder();
        synchronized (LINES) {
            for (String s : LINES) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    public static void subscribe(Listener l) {
        synchronized (DELTA) {
            if (!DELTA.contains(l)) DELTA.add(l);
        }
    }

    public static void unsubscribe(Listener l) {
        synchronized (DELTA) {
            DELTA.remove(l);
        }
    }
}
