package de.syss.MifareClassicTool.hce;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import de.syss.MifareClassicTool.R;

/**
 * HCE 诊断页：展示当前凭证状态和持久化的读头交互日志，支持刷新、复制、分享、清空。
 */
public class HceDiagnosticsActivity extends AppCompatActivity {
    private static final int DISPLAY_MAX_LINES = 200;
    private static final int DISPLAY_MAX_CHARS = 16000;

    private TextView infoView;
    private TextView logMetaView;
    private TextView logView;
    private String cachedLog = "";

    private int color(int resId) {
        return ContextCompat.getColor(this, resId);
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Toast.makeText(this, R.string.hce_requires_android_m, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.hce_page_bg));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        // 当前凭证信息卡片
        LinearLayout infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        infoCard.setBackground(roundRect(color(R.color.hce_card_bg),
                color(R.color.hce_card_stroke), dp(1), dp(16)));

        TextView infoTitle = new TextView(this);
        infoTitle.setText(R.string.hce_diag_info_title);
        infoTitle.setTextSize(15f);
        infoTitle.setTypeface(null, Typeface.BOLD);
        infoTitle.setTextColor(color(R.color.hce_text_primary));
        infoCard.addView(infoTitle);

        infoView = new TextView(this);
        infoView.setTextSize(12f);
        infoView.setTypeface(Typeface.MONOSPACE);
        infoView.setTextColor(color(R.color.hce_text_secondary));
        infoView.setLineSpacing(dp(2), 1f);
        infoView.setPadding(0, dp(8), 0, 0);
        infoView.setTextIsSelectable(true);
        infoCard.addView(infoView);
        root.addView(infoCard);

        // 操作按钮：刷新 / 复制
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.topMargin = dp(14);
        root.addView(row1, r1lp);

        TextView refreshBtn = makeButton(R.string.hce_diag_refresh,
                R.color.hce_outline_button_bg, R.color.hce_accent,
                R.color.hce_card_stroke);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refresh();
            }
        });
        row1.addView(refreshBtn, weightedParams(0, 1f, 0));

        TextView copyBtn = makeButton(R.string.hce_diag_copy_log,
                R.color.hce_outline_button_bg, R.color.hce_accent,
                R.color.hce_card_stroke);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyLog();
            }
        });
        row1.addView(copyBtn, weightedParams(dp(10), 1f, 0));

        // 操作按钮：分享 / 清空
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(10);
        root.addView(row2, r2lp);

        TextView shareBtn = makeButton(R.string.hce_diag_share_log,
                R.color.hce_accent, R.color.hce_on_accent, 0);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLog();
            }
        });
        row2.addView(shareBtn, weightedParams(0, 1f, 0));

        TextView clearBtn = makeButton(R.string.hce_diag_clear_log,
                R.color.hce_outline_button_bg, R.color.hce_danger,
                R.color.hce_card_stroke);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearLog();
            }
        });
        row2.addView(clearBtn, weightedParams(dp(10), 1f, 0));

        // 安全提示
        TextView note = new TextView(this);
        note.setText(R.string.hce_diag_note);
        note.setTextSize(11.5f);
        note.setTextColor(color(R.color.hce_text_tertiary));
        note.setLineSpacing(dp(1), 1f);
        note.setPadding(dp(2), dp(12), dp(2), dp(12));
        root.addView(note);

        // 日志标题与内容
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView logTitle = new TextView(this);
        logTitle.setText(R.string.hce_diag_log_title);
        logTitle.setTextSize(15f);
        logTitle.setTypeface(null, Typeface.BOLD);
        logTitle.setTextColor(color(R.color.hce_text_primary));
        logHeader.addView(logTitle);

        logMetaView = new TextView(this);
        logMetaView.setTextSize(11f);
        logMetaView.setTextColor(color(R.color.hce_text_tertiary));
        logMetaView.setPadding(dp(8), 0, 0, 0);
        logHeader.addView(logMetaView);
        root.addView(logHeader);

        logView = new TextView(this);
        logView.setTextSize(11f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(color(R.color.hce_text_primary));
        logView.setTextIsSelectable(true);
        logView.setLineSpacing(dp(2), 1f);
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        logView.setBackground(roundRect(color(R.color.hce_input_bg),
                color(R.color.hce_card_stroke), dp(1), dp(12)));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(8);
        root.addView(logView, llp);

        refresh();
    }

    private void refresh() {
        logMetaView.setText(R.string.hce_diag_loading);
        new Thread(new Runnable() {
            @Override
            public void run() {
                Context ctx = getApplicationContext();
                CredentialStore.Card active = CredentialStore.getActiveCard(ctx);
                final String info;
                if (active == null) {
                    info = getString(R.string.hce_diag_no_card);
                } else {
                    String kid;
                    try {
                        kid = CredentialStore.keyIdHex(ctx, active);
                    } catch (Exception e) {
                        kid = "ERR";
                    }
                    info = active.name + " / " + active.cardNo + "\n"
                            + getString(R.string.hce_keyid_counter, kid, active.counter) + "\n"
                            + getString(R.string.hce_diag_aid,
                                    CredentialStore.toHex(HceProtocol.AID));
                }
                final String log = HceDebugLog.readLog(ctx);
                final String display = tailForDisplay(log);
                final int lineCount = countLines(log);
                final boolean truncated = !display.equals(log);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        cachedLog = log;
                        infoView.setText(info);
                        if (TextUtils.isEmpty(log)) {
                            logView.setText(R.string.hce_diag_log_empty);
                            logMetaView.setText(getString(R.string.hce_diag_log_lines, 0));
                        } else {
                            logView.setText(display);
                            logMetaView.setText(truncated
                                    ? getString(R.string.hce_diag_log_truncated)
                                    : getString(R.string.hce_diag_log_lines, lineCount));
                        }
                    }
                });
            }
        }).start();
    }

    private void copyLog() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String log = HceDebugLog.readLog(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (TextUtils.isEmpty(log)) {
                            Toast.makeText(HceDiagnosticsActivity.this,
                                    R.string.hce_diag_no_log, Toast.LENGTH_SHORT).show();
                            return;
                        }
                        ClipboardManager cm = (ClipboardManager)
                                getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("hce_reader.log", log));
                        }
                        Toast.makeText(HceDiagnosticsActivity.this,
                                R.string.hce_diag_log_copied, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void shareLog() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String log = HceDebugLog.readLog(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (TextUtils.isEmpty(log)) {
                            Toast.makeText(HceDiagnosticsActivity.this,
                                    R.string.hce_diag_no_log, Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/plain");
                        send.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.hce_diag_share_title));
                        send.putExtra(Intent.EXTRA_TEXT, log);
                        try {
                            startActivity(Intent.createChooser(send,
                                    getString(R.string.hce_diag_share_title)));
                        } catch (Exception e) {
                            Toast.makeText(HceDiagnosticsActivity.this,
                                    R.string.hce_share_unavailable, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void confirmClearLog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.hce_diag_clear_confirm_title)
                .setMessage(R.string.hce_diag_clear_confirm_msg)
                .setPositiveButton(R.string.hce_diag_clear_log,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                clearLog();
                            }
                        })
                .setNegativeButton(R.string.hce_cancel, null)
                .show();
    }

    private void clearLog() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = HceDebugLog.clearLog(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        Toast.makeText(HceDiagnosticsActivity.this,
                                ok ? R.string.hce_diag_cleared : R.string.hce_diag_clear_failed,
                                Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
            }
        }).start();
    }

    private static String tailForDisplay(String log) {
        if (TextUtils.isEmpty(log)) return "";
        int end = log.length();
        int start = 0;
        int linesSeen = 0;
        int idx = end - 1;
        if (idx >= 0 && log.charAt(idx) == '\n') idx--;
        while (idx >= 0) {
            if (log.charAt(idx) == '\n') {
                linesSeen++;
                if (linesSeen >= DISPLAY_MAX_LINES) {
                    start = idx + 1;
                    break;
                }
            }
            idx--;
        }
        if (end - start > DISPLAY_MAX_CHARS) {
            int cut = end - DISPLAY_MAX_CHARS;
            int nl = log.indexOf('\n', cut);
            if (nl >= 0 && nl < end) cut = nl + 1;
            start = Math.max(start, cut);
        }
        return log.substring(start);
    }

    private static int countLines(String log) {
        if (TextUtils.isEmpty(log)) return 0;
        int lines = 0;
        for (int i = 0; i < log.length(); i++) {
            if (log.charAt(i) == '\n') lines++;
        }
        if (log.charAt(log.length() - 1) != '\n') lines++;
        return lines;
    }

    private TextView makeButton(int textRes, int bgRes, int textColorRes, int strokeRes) {
        TextView btn = new TextView(this);
        btn.setText(textRes);
        btn.setTextSize(13f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setTextColor(color(textColorRes));
        btn.setPadding(dp(12), dp(11), dp(12), dp(11));
        btn.setClickable(true);
        btn.setFocusable(true);
        Drawable bg = strokeRes == 0
                ? ripple(color(bgRes), 0, 0, dp(12))
                : ripple(color(bgRes), color(strokeRes), dp(1), dp(12));
        btn.setBackground(bg);
        return btn;
    }

    private LinearLayout.LayoutParams weightedParams(int leftMargin, float weight, int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = leftMargin;
        lp.topMargin = topMargin;
        return lp;
    }

    private GradientDrawable roundRect(int fill, int stroke, int strokeWidth, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (strokeWidth > 0) d.setStroke(strokeWidth, stroke);
        return d;
    }

    private Drawable ripple(int fill, int stroke, int strokeWidth, float radius) {
        GradientDrawable content = roundRect(fill, stroke, strokeWidth, radius);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(color(R.color.hce_ripple)),
                content, mask);
    }
}