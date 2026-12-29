package de.syss.MifareClassicTool.hce;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * HCE 与读头交互的持久化诊断日志。
 *
 * 同时写入 logcat（tag: HceReader）和应用私有文件 files/hce_reader.log，
 * 便于拔掉数据线、拿手机去读头测试后再回来分析。
 * 文件循环保留最近约 128 KB（超限时裁掉前半，保留约 64 KB）。
 */
final class HceDebugLog {
    static final String TAG = "HceReader";
    static final String FILE_NAME = "hce_reader.log";
    private static final int MAX_BYTES = 128 * 1024;
    private static final int KEEP_BYTES = 64 * 1024;

    private HceDebugLog() {
    }

    static synchronized void i(Context context, String event, String message) {
        Log.i(TAG, event + ": " + message);
        append(context, format("I", event, message));
    }

    static synchronized void w(Context context, String event, String message) {
        Log.w(TAG, event + ": " + message);
        append(context, format("W", event, message));
    }

    static synchronized void e(Context context, String event, String message) {
        Log.e(TAG, event + ": " + message);
        append(context, format("E", event, message));
    }

    private static String format(String level, String event, String message) {
        String time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        return time + " " + level + "/" + event + " " + message + "\n";
    }

    private static void append(Context context, String line) {
        if (context == null) return;
        try {
            File file = new File(context.getFilesDir(), FILE_NAME);
            byte[] data = line.getBytes(StandardCharsets.UTF_8);
            if (file.length() + data.length > MAX_BYTES) {
                byte[] old = new byte[(int) file.length()];
                int off = 0;
                try (FileInputStream in = new FileInputStream(file)) {
                    while (off < old.length) {
                        int n = in.read(old, off, old.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                }
                int keep = Math.min(KEEP_BYTES, off);
                try (FileOutputStream out = new FileOutputStream(file, false)) {
                    out.write("---- log trimmed ----\n".getBytes(StandardCharsets.UTF_8));
                    out.write(old, off - keep, keep);
                }
            }
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(data);
            }
        } catch (Throwable ignored) {
            // 日志失败绝不影响刷手机开门
        }
    }
}