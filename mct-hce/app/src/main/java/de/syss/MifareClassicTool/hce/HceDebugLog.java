package de.syss.MifareClassicTool.hce;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * HCE 与读头交互的持久化诊断日志。
 *
 * 同时写入 logcat（tag: HceReader）和应用私有文件 files/hce_reader.log。
 * 文件写入放到单线程后台队列里完成，避免在 NFC 应答线程上做同步磁盘 I/O；
 * 队列有界（最多积压 256 条），满了丢弃最旧日志，绝不阻塞刷卡。
 * 文件循环保留最近约 128 KB（超限时裁掉前半，保留约 64 KB）。
 */
final class HceDebugLog {
    static final String TAG = "HceReader";
    static final String FILE_NAME = "hce_reader.log";
    private static final int MAX_BYTES = 128 * 1024;
    private static final int KEEP_BYTES = 64 * 1024;
    private static final Object FILE_LOCK = new Object();

    private static final ExecutorService WRITER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(256),
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "HceDebugLog");
                    t.setDaemon(true);
                    return t;
                }
            },
            new ThreadPoolExecutor.DiscardOldestPolicy());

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

    /** 读取完整日志（会等待队列里已提交的写入完成，需在后台线程调用）。 */
    static String readLog(Context context) {
        final Context app = appContext(context);
        if (app == null) return "";
        try {
            Future<String> f = WRITER.submit(new Callable<String>() {
                @Override
                public String call() {
                    synchronized (FILE_LOCK) {
                        File file = new File(app.getFilesDir(), FILE_NAME);
                        if (!file.exists() || file.length() == 0) return "";
                        try (InputStream in = new FileInputStream(file)) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                            }
                            return new String(out.toByteArray(), StandardCharsets.UTF_8);
                        } catch (Throwable t) {
                            return "";
                        }
                    }
                }
            });
            return f.get(2, TimeUnit.SECONDS);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 清空日志（会等待队列里已提交的写入完成，需在后台线程调用）。 */
    static boolean clearLog(Context context) {
        final Context app = appContext(context);
        if (app == null) return false;
        try {
            Future<Boolean> f = WRITER.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    synchronized (FILE_LOCK) {
                        File file = new File(app.getFilesDir(), FILE_NAME);
                        if (!file.exists()) return true;
                        if (file.delete()) return true;
                        return truncate(file);
                    }
                }
            });
            Boolean result = f.get(2, TimeUnit.SECONDS);
            return result != null && result;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean truncate(File file) {
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String format(String level, String event, String message) {
        String time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        return time + " " + level + "/" + event + " " + message + "\n";
    }

    private static Context appContext(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    private static void append(Context context, String line) {
        final Context app = appContext(context);
        if (app == null) return;
        final String data = line;
        try {
            WRITER.execute(new Runnable() {
                @Override
                public void run() {
                    synchronized (FILE_LOCK) {
                        try {
                            File file = new File(app.getFilesDir(), FILE_NAME);
                            byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
                            if (file.length() + bytes.length > MAX_BYTES) {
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
                                out.write(bytes);
                            }
                        } catch (Throwable ignored) {
                            // 日志失败绝不影响刷手机开门
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
            // 队列满/关闭时丢弃日志，不影响刷卡
        }
    }
}