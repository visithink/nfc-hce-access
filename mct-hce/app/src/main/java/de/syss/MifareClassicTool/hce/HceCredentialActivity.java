package de.syss.MifareClassicTool.hce;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.syss.MifareClassicTool.R;

/**
 * HCE 门禁凭证页面（多卡片 / UI 优化版）。
 *
 * 结构：顶部大卡片显示当前使用卡片；「我的门禁卡」列表点击即切换，⋮ 菜单提供复制公钥/编辑/删除；
 * 「添加门禁卡」弹窗内以贴卡读取为主操作，同时支持粘贴/手动输入 UID，添加后自动设为当前卡片。
 */
public class HceCredentialActivity extends AppCompatActivity {

    private static final byte[] TEST_NONCE = new byte[] {
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
            0x08, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F,
    };
    private static final Pattern UID_GROUP_PATTERN =
            Pattern.compile("(?i)(?<![0-9A-F])((?:[0-9A-F]{2}[:\\-\\s]?){4})(?![0-9A-F])");
    private static final Pattern UID_PATTERN =
            Pattern.compile("(?i)(?<![0-9A-F])([0-9A-F]{8})(?![0-9A-F])");

    private static final class CardRow {
        final CredentialStore.Card card;
        final String keyIdHex;

        CardRow(CredentialStore.Card card, String keyIdHex) {
            this.card = card;
            this.keyIdHex = keyIdHex;
        }
    }

    private TextView heroNameView;
    private TextView heroCardNoView;
    private TextView heroMetaView;
    private TextView heroCopyBtn;
    private TextView cardsCountView;
    private LinearLayout cardsContainer;
    private TextView selfTestView;

    private CredentialStore.Card activeCard;
    private NfcAdapter nfcAdapter;
    private boolean readingCard;

    // 添加卡片弹窗控件
    private AlertDialog addDialog;
    private EditText addNameEt;
    private EditText addUidEt;
    private View addStatusRow;
    private TextView addStatusView;
    private ProgressBar addProgress;
    private boolean addInProgress;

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
            Toast.makeText(this, R.string.hce_requires_android_m,
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        nfcAdapter = NfcAdapter.getDefaultAdapter(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.hce_page_bg));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        // ---------- 顶部：当前使用卡片 ----------
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] { color(R.color.hce_hero_start), color(R.color.hce_hero_end) });
        heroBg.setCornerRadius(dp(20));
        hero.setBackground(heroBg);
        if (Build.VERSION.SDK_INT >= 21) {
            hero.setElevation(dp(3));
        }
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.bottomMargin = dp(20);
        root.addView(hero, heroLp);

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView currentLabel = new TextView(this);
        currentLabel.setText(R.string.hce_current_label);
        currentLabel.setTextSize(12f);
        currentLabel.setTypeface(null, Typeface.BOLD);
        currentLabel.setTextColor(color(R.color.hce_hero_subtext));
        currentLabel.setLetterSpacing(0.06f);
        heroTop.addView(currentLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroTop.addView(new NfcGlyphView(this, color(R.color.hce_hero_subtext), 34, 2.2f));
        hero.addView(heroTop);

        heroNameView = new TextView(this);
        heroNameView.setTextSize(22f);
        heroNameView.setTypeface(null, Typeface.BOLD);
        heroNameView.setTextColor(color(R.color.hce_hero_text));
        heroNameView.setPadding(0, dp(4), 0, 0);
        hero.addView(heroNameView);

        heroCardNoView = new TextView(this);
        heroCardNoView.setTextSize(24f);
        heroCardNoView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        heroCardNoView.setLetterSpacing(0.08f);
        heroCardNoView.setTextColor(color(R.color.hce_hero_text));
        heroCardNoView.setPadding(0, dp(2), 0, 0);
        hero.addView(heroCardNoView);

        heroMetaView = new TextView(this);
        heroMetaView.setTextSize(11.5f);
        heroMetaView.setTextColor(color(R.color.hce_hero_subtext));
        heroMetaView.setPadding(0, dp(4), 0, 0);
        hero.addView(heroMetaView);

        LinearLayout heroBottom = new LinearLayout(this);
        heroBottom.setOrientation(LinearLayout.HORIZONTAL);
        heroBottom.setGravity(Gravity.CENTER_VERTICAL);
        heroBottom.setPadding(0, dp(12), 0, 0);

        TextView heroHint = new TextView(this);
        heroHint.setText(R.string.hce_hero_hint);
        heroHint.setTextSize(11.5f);
        heroHint.setTextColor(color(R.color.hce_hero_subtext));
        heroBottom.addView(heroHint, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        heroCopyBtn = buildButton(getString(R.string.hce_copy_pubkey),
                R.color.hce_hero_button_bg, R.color.hce_hero_text, 0, 0, 999, 12, 6, 12f);
        heroCopyBtn.setMinHeight(0);
        heroCopyBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        heroCopyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeCard != null) {
                    copyPubKey(activeCard);
                }
            }
        });
        heroBottom.addView(heroCopyBtn);
        hero.addView(heroBottom);

        // ---------- 我的门禁卡 ----------
        LinearLayout sectionHeader = new LinearLayout(this);
        sectionHeader.setOrientation(LinearLayout.HORIZONTAL);
        sectionHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView sectionTitle = new TextView(this);
        sectionTitle.setText(R.string.hce_cards_section);
        sectionTitle.setTextSize(17f);
        sectionTitle.setTypeface(null, Typeface.BOLD);
        sectionTitle.setTextColor(color(R.color.hce_text_primary));
        sectionHeader.addView(sectionTitle);

        cardsCountView = new TextView(this);
        cardsCountView.setTextSize(12f);
        cardsCountView.setTextColor(color(R.color.hce_text_secondary));
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.leftMargin = dp(8);
        sectionHeader.addView(cardsCountView, countLp);

        View spacer = new View(this);
        sectionHeader.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView addBtn = buildButton(getString(R.string.hce_add_card_button),
                R.color.hce_accent, R.color.hce_on_accent, 0, 0, 12, 14, 10, 13.5f);
        if (Build.VERSION.SDK_INT >= 21) {
            addBtn.setElevation(dp(1.5f));
        }
        addBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddCardDialog();
            }
        });
        sectionHeader.addView(addBtn);
        root.addView(sectionHeader);

        TextView tip = new TextView(this);
        tip.setText(R.string.hce_cards_tip);
        tip.setTextSize(11.5f);
        tip.setTextColor(color(R.color.hce_text_tertiary));
        tip.setPadding(0, dp(6), 0, dp(2));
        root.addView(tip);

        cardsContainer = new LinearLayout(this);
        cardsContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(cardsContainer);

        // ---------- 自检（安静入口） ----------
        TextView selfTestBtn = buildButton(getString(R.string.hce_self_test_current),
                R.color.hce_outline_button_bg, R.color.hce_accent,
                R.color.hce_card_stroke, 1, 12, 12, 11, 13f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(18);
        selfTestBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSelfTest();
            }
        });
        root.addView(selfTestBtn, slp);

        // ---------- 诊断日志入口 ----------
        TextView diagBtn = buildButton(getString(R.string.hce_diagnostics_button),
                R.color.hce_outline_button_bg, R.color.hce_text_secondary,
                R.color.hce_card_stroke, 1, 12, 12, 11, 13f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(10);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(HceCredentialActivity.this,
                        HceDiagnosticsActivity.class));
            }
        });
        root.addView(diagBtn, dlp);

        selfTestView = new TextView(this);
        selfTestView.setTextSize(11.5f);
        selfTestView.setTypeface(Typeface.MONOSPACE);
        selfTestView.setTextColor(color(R.color.hce_text_secondary));
        selfTestView.setTextIsSelectable(true);
        selfTestView.setPadding(dp(4), dp(8), dp(4), 0);
        selfTestView.setVisibility(View.GONE);
        root.addView(selfTestView);

        refreshAll();
    }

    @Override
    protected void onPause() {
        super.onPause();
        boolean wasReading = readingCard;
        stopUidRead();
        if (wasReading && addDialog != null && addDialog.isShowing()) {
            showAddStatus(getString(R.string.hce_scan_paused), true, false);
        }
    }

    // =====================================================================================
    // 列表与顶部卡片刷新
    // =====================================================================================

    private void refreshAll() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Context ctx = getApplicationContext();
                final CredentialStore.Card active = CredentialStore.getActiveCard(ctx);
                final String activeId = active != null ? active.id : null;
                final List<CardRow> rows = new ArrayList<>();
                for (CredentialStore.Card c : CredentialStore.listCards(ctx)) {
                    String kid;
                    try {
                        kid = CredentialStore.keyIdHex(ctx, c);
                    } catch (Exception e) {
                        kid = "ERR";
                    }
                    rows.add(new CardRow(c, kid));
                }
                String kid = null;
                if (active != null) {
                    try {
                        kid = CredentialStore.keyIdHex(ctx, active);
                    } catch (Exception e) {
                        kid = "ERR";
                    }
                }
                final String activeKid = kid;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        activeCard = active;
                        updateHero(active, activeKid);
                        cardsCountView.setText(getString(R.string.hce_cards_count, rows.size()));
                        rebuildCards(rows, activeId);
                    }
                });
            }
        }).start();
    }

    private void updateHero(CredentialStore.Card active, String kid) {
        if (active == null) {
            heroNameView.setText(R.string.hce_hero_empty_name);
            heroCardNoView.setText(R.string.hce_hero_empty_no);
            heroMetaView.setText(R.string.hce_hero_empty_meta);
            heroCopyBtn.setVisibility(View.GONE);
        } else {
            heroNameView.setText(active.name);
            heroCardNoView.setText(active.cardNo);
            heroMetaView.setText(getString(R.string.hce_keyid_counter, kid, active.counter));
            heroCopyBtn.setVisibility(View.VISIBLE);
        }
    }

    private void rebuildCards(List<CardRow> rows, String activeId) {
        cardsContainer.removeAllViews();
        if (rows.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(dp(24), dp(26), dp(24), dp(26));
            empty.setBackground(roundRect(color(R.color.hce_card_bg),
                    color(R.color.hce_card_stroke), dp(1), dp(16)));

            TextView title = new TextView(this);
            title.setText(R.string.hce_no_cards);
            title.setTextSize(15f);
            title.setTypeface(null, Typeface.BOLD);
            title.setTextColor(color(R.color.hce_text_primary));
            empty.addView(title);

            TextView hint = new TextView(this);
            hint.setText(R.string.hce_empty_hint);
            hint.setTextSize(12.5f);
            hint.setTextColor(color(R.color.hce_text_secondary));
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(0, dp(6), 0, 0);
            empty.addView(hint);

            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(10);
            cardsContainer.addView(empty, elp);
            return;
        }
        for (CardRow row : rows) {
            cardsContainer.addView(buildCardItem(row, row.card.id.equals(activeId)));
        }
    }

    private View buildCardItem(final CardRow row, final boolean active) {
        final CredentialStore.Card card = row.card;
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(dp(16), dp(14), dp(4), dp(14));
        item.setBackground(rippleBackground(
                color(R.color.hce_card_bg),
                active ? color(R.color.hce_accent) : color(R.color.hce_card_stroke),
                dp(active ? 2 : 1), dp(16), false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        item.setLayoutParams(lp);
        item.setClickable(true);
        item.setFocusable(true);
        item.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!active) {
                    activateCard(card);
                }
            }
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(card.name);
        name.setTextSize(17f);
        name.setTypeface(null, Typeface.BOLD);
        name.setTextColor(color(R.color.hce_text_primary));
        name.setMaxLines(1);
        nameRow.addView(name);

        if (active) {
            TextView chip = new TextView(this);
            chip.setText(R.string.hce_active_badge);
            chip.setTextSize(11f);
            chip.setTypeface(null, Typeface.BOLD);
            chip.setTextColor(color(R.color.hce_chip_text));
            chip.setPadding(dp(8), dp(2), dp(8), dp(3));
            chip.setBackground(roundRect(color(R.color.hce_chip_bg), 0, 0, dp(999)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(8);
            nameRow.addView(chip, clp);
        }
        left.addView(nameRow);

        TextView cardNo = new TextView(this);
        cardNo.setText(card.cardNo);
        cardNo.setTextSize(20f);
        cardNo.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        cardNo.setLetterSpacing(0.08f);
        cardNo.setTextColor(color(R.color.hce_text_primary));
        cardNo.setPadding(0, dp(4), 0, 0);
        left.addView(cardNo);

        TextView meta = new TextView(this);
        meta.setText(getString(R.string.hce_keyid_counter, row.keyIdHex, card.counter));
        meta.setTextSize(11.5f);
        meta.setTextColor(color(R.color.hce_text_secondary));
        meta.setPadding(0, dp(2), 0, 0);
        left.addView(meta);

        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView more = new TextView(this);
        more.setText("⋮");
        more.setTextSize(22f);
        more.setGravity(Gravity.CENTER);
        more.setTextColor(color(R.color.hce_text_secondary));
        more.setContentDescription(getString(R.string.hce_menu_more));
        more.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        more.setBackground(rippleBackground(0x00000000, 0, 0, dp(22), true));
        more.setClickable(true);
        more.setFocusable(true);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCardMenu(v, row, active);
            }
        });
        top.addView(more);

        item.addView(top);
        return item;
    }

    private void activateCard(CredentialStore.Card card) {
        if (CredentialStore.setActiveCard(this, card.id)) {
            Toast.makeText(this, getString(R.string.hce_set_active_ok, card.name),
                    Toast.LENGTH_SHORT).show();
            refreshAll();
        }
    }

    private void showCardMenu(View anchor, final CardRow row, final boolean active) {
        PopupMenu popup = new PopupMenu(this, anchor);
        if (!active) {
            popup.getMenu().add(0, 1, 0, R.string.hce_menu_set_active);
        }
        popup.getMenu().add(0, 2, 1, R.string.hce_menu_copy_pubkey);
        popup.getMenu().add(0, 3, 2, R.string.hce_menu_export_registration);
        popup.getMenu().add(0, 4, 3, R.string.hce_menu_edit);
        popup.getMenu().add(0, 5, 4, R.string.hce_menu_delete);
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                switch (item.getItemId()) {
                    case 1:
                        activateCard(row.card);
                        return true;
                    case 2:
                        copyPubKey(row.card);
                        return true;
                    case 3:
                        exportRegistrationPackage(row.card);
                        return true;
                    case 4:
                        showEditDialog(row.card);
                        return true;
                    case 5:
                        confirmDelete(row.card);
                        return true;
                }
                return false;
            }
        });
        popup.show();
    }

    // =====================================================================================
    // 添加卡片弹窗（贴卡优先 + 手动输入 / 粘贴）
    // =====================================================================================

    private void showAddCardDialog() {
        if (addDialog != null && addDialog.isShowing()) {
            return;
        }
        final int padH = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, dp(18), padH, dp(14));

        TextView title = new TextView(this);
        title.setText(R.string.hce_add_title_new);
        title.setTextSize(19f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(color(R.color.hce_text_primary));
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.hce_add_subtitle);
        subtitle.setTextSize(12.5f);
        subtitle.setTextColor(color(R.color.hce_text_secondary));
        subtitle.setPadding(0, dp(4), 0, dp(10));
        root.addView(subtitle);

        root.addView(makeFieldLabel(R.string.hce_add_name_label));
        final EditText nameEt = new EditText(this);
        styleInput(nameEt, getString(R.string.hce_add_name_hint_new));
        nameEt.setFilters(new InputFilter[] { new InputFilter.LengthFilter(24) });
        nameEt.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        root.addView(nameEt);
        addNameEt = nameEt;

        // 贴卡读取大卡片
        final LinearLayout scan = new LinearLayout(this);
        scan.setOrientation(LinearLayout.HORIZONTAL);
        scan.setGravity(Gravity.CENTER_VERTICAL);
        scan.setPadding(dp(14), dp(12), dp(14), dp(12));
        scan.setBackground(rippleBackground(color(R.color.hce_scan_bg),
                color(R.color.hce_scan_stroke), dp(1), dp(14), false));
        scan.setClickable(true);
        scan.setFocusable(true);
        scan.addView(new NfcGlyphView(this, color(R.color.hce_accent), 30, 2.2f));

        LinearLayout scanText = new LinearLayout(this);
        scanText.setOrientation(LinearLayout.VERTICAL);
        scanText.setPadding(dp(12), 0, 0, 0);
        TextView scanTitle = new TextView(this);
        scanTitle.setText(R.string.hce_scan_title);
        scanTitle.setTextSize(15f);
        scanTitle.setTypeface(null, Typeface.BOLD);
        scanTitle.setTextColor(color(R.color.hce_accent));
        scanText.addView(scanTitle);
        TextView scanDesc = new TextView(this);
        scanDesc.setText(R.string.hce_scan_desc);
        scanDesc.setTextSize(12f);
        scanDesc.setTextColor(color(R.color.hce_text_secondary));
        scanDesc.setPadding(0, dp(3), 0, 0);
        scanText.addView(scanDesc);
        scan.addView(scanText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams scanLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scanLp.topMargin = dp(12);
        root.addView(scan, scanLp);
        scan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScanForAdd();
            }
        });

        TextView orTv = new TextView(this);
        orTv.setText(R.string.hce_scan_or);
        orTv.setTextSize(11.5f);
        orTv.setTextColor(color(R.color.hce_text_tertiary));
        orTv.setGravity(Gravity.CENTER);
        orTv.setPadding(0, dp(12), 0, dp(2));
        root.addView(orTv);

        root.addView(makeFieldLabel(R.string.hce_uid_label));
        LinearLayout uidRow = new LinearLayout(this);
        uidRow.setOrientation(LinearLayout.HORIZONTAL);
        uidRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText uidEt = new EditText(this);
        styleInput(uidEt, getString(R.string.hce_uid_hint));
        uidEt.setFilters(new InputFilter[] {
                new InputFilter.LengthFilter(8), new InputFilter.AllCaps(),
        });
        uidEt.setKeyListener(DigitsKeyListener.getInstance("0123456789ABCDEFabcdef"));
        uidEt.setTypeface(Typeface.MONOSPACE);
        uidEt.setLetterSpacing(0.08f);
        uidEt.setImeOptions(EditorInfo.IME_ACTION_DONE);
        uidEt.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submitManualAdd();
                    return true;
                }
                return false;
            }
        });
        uidRow.addView(uidEt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addUidEt = uidEt;

        TextView pasteBtn = buildButton(getString(R.string.hce_paste),
                R.color.hce_outline_button_bg, R.color.hce_accent,
                R.color.hce_card_stroke, 1, 12, 12, 10, 13f);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(8);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteUidInto(uidEt);
            }
        });
        uidRow.addView(pasteBtn, plp);
        root.addView(uidRow);

        // 状态区（扫描提示 / 校验错误）
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, dp(10), 0, 0);
        statusRow.setVisibility(View.GONE);

        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        if (Build.VERSION.SDK_INT >= 21) {
            progress.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.hce_accent)));
        }
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(dp(16), dp(16));
        pblp.rightMargin = dp(8);
        statusRow.addView(progress, pblp);

        TextView statusTv = new TextView(this);
        statusTv.setTextSize(12.5f);
        statusTv.setTextColor(color(R.color.hce_accent));
        statusRow.addView(statusTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(statusRow);
        addStatusRow = statusRow;
        addStatusView = statusTv;
        addProgress = progress;

        // 底部按钮
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.setPadding(0, dp(14), 0, 0);

        TextView cancelBtn = buildButton(getString(R.string.hce_cancel),
                R.color.hce_outline_button_bg, R.color.hce_text_secondary,
                R.color.hce_card_stroke, 1, 12, 12, 12, 14f);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (addDialog != null) {
                    addDialog.dismiss();
                }
            }
        });
        btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView addBtn = buildButton(getString(R.string.hce_add_and_use),
                R.color.hce_accent, R.color.hce_on_accent, 0, 0, 12, 14, 12, 14f);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        alp.leftMargin = dp(10);
        addBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitManualAdd();
            }
        });
        btnRow.addView(addBtn, alp);
        root.addView(btnRow);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(root).create();
        addDialog = dialog;
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                styleDialogWindow(dialog);
                Window w = dialog.getWindow();
                if (w != null) {
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                }
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (addDialog == dialog) {
                    stopUidRead();
                    addDialog = null;
                    addNameEt = null;
                    addUidEt = null;
                    addStatusRow = null;
                    addStatusView = null;
                    addProgress = null;
                    addInProgress = false;
                }
            }
        });
        dialog.show();
    }

    private void startScanForAdd() {
        if (addDialog == null || !addDialog.isShowing() || readingCard) {
            return;
        }
        if (nfcAdapter == null) {
            nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        }
        if (nfcAdapter == null) {
            showAddStatus(getString(R.string.hce_nfc_unavailable), true, false);
            return;
        }
        if (!nfcAdapter.isEnabled()) {
            showAddStatus(getString(R.string.hce_nfc_unavailable), true, false);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.hce_nfc_disabled_title)
                    .setMessage(R.string.hce_nfc_disabled_msg)
                    .setPositiveButton(R.string.hce_go_settings, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            try {
                                startActivity(new Intent(Settings.ACTION_NFC_SETTINGS));
                            } catch (Exception ignored) {
                            }
                        }
                    })
                    .setNegativeButton(R.string.hce_cancel, null)
                    .show();
            return;
        }
        readingCard = true;
        showAddStatus(getString(R.string.hce_scan_waiting), false, true);
        nfcAdapter.enableReaderMode(this,
                new NfcAdapter.ReaderCallback() {
                    @Override
                    public void onTagDiscovered(final Tag tag) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                onCardScanned(tag);
                            }
                        });
                    }
                },
                NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null);
    }

    private void stopUidRead() {
        if (readingCard) {
            readingCard = false;
            try {
                if (nfcAdapter != null) {
                    nfcAdapter.disableReaderMode(this);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void onCardScanned(Tag tag) {
        if (!readingCard) {
            return;
        }
        stopUidRead();
        if (addDialog == null || !addDialog.isShowing()) {
            return;
        }
        byte[] uid = tag.getId();
        if (uid == null || uid.length != 4) {
            String bad = uid == null ? "null" : CredentialStore.toHex(uid);
            showAddStatus(getString(R.string.hce_read_card_bad) + " (" + bad + ")", true, false);
            return;
        }
        String hex = CredentialStore.toHex(uid);
        showAddStatus(getString(R.string.hce_found_uid, hex), false, true);
        String typedName = addNameEt != null ? addNameEt.getText().toString().trim() : "";
        addCardAndActivate(typedName, hex);
    }

    private void submitManualAdd() {
        if (addDialog == null || !addDialog.isShowing() || addInProgress) {
            return;
        }
        String no = CredentialStore.normalizeCardNo(
                addUidEt != null ? addUidEt.getText().toString() : "");
        if (no == null) {
            showAddStatus(getString(R.string.hce_invalid_card_no), true, false);
            if (addUidEt != null) {
                addUidEt.requestFocus();
            }
            return;
        }
        if (readingCard) {
            stopUidRead();
        }
        String typedName = addNameEt != null ? addNameEt.getText().toString().trim() : "";
        addCardAndActivate(typedName, no);
    }

    private void addCardAndActivate(final String name, final String cardNo) {
        if (addInProgress) {
            return;
        }
        addInProgress = true;
        showAddStatus(getString(R.string.hce_adding, cardNo), false, true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Context ctx = getApplicationContext();
                final CredentialStore.Card existing = CredentialStore.findByCardNo(ctx, cardNo);
                if (existing != null) {
                    CredentialStore.setActiveCard(ctx, existing.id);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            finishAdd();
                            Toast.makeText(HceCredentialActivity.this,
                                    getString(R.string.hce_card_exists_switched,
                                            existing.name, existing.cardNo),
                                    Toast.LENGTH_SHORT).show();
                            refreshAll();
                        }
                    });
                    return;
                }
                try {
                    final CredentialStore.Card added = CredentialStore.addCard(ctx, name, cardNo);
                    if (added == null) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                addInProgress = false;
                                showAddStatus(getString(R.string.hce_add_card_dup, cardNo),
                                        true, false);
                            }
                        });
                        return;
                    }
                    CredentialStore.setActiveCard(ctx, added.id);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            finishAdd();
                            Toast.makeText(HceCredentialActivity.this,
                                    getString(R.string.hce_added_and_active,
                                            added.name, added.cardNo),
                                    Toast.LENGTH_SHORT).show();
                            refreshAll();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            addInProgress = false;
                            showAddStatus(getString(R.string.hce_add_failed,
                                    String.valueOf(e.getMessage())), true, false);
                        }
                    });
                }
            }
        }).start();
    }

    private void finishAdd() {
        addInProgress = false;
        if (addDialog != null) {
            addDialog.dismiss();
        }
    }

    private void showAddStatus(String msg, boolean error, boolean busy) {
        if (addStatusRow == null || addStatusView == null) {
            return;
        }
        addStatusRow.setVisibility(View.VISIBLE);
        addStatusView.setText(msg);
        addStatusView.setTextColor(color(error ? R.color.hce_danger : R.color.hce_accent));
        if (addProgress != null) {
            addProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        }
    }

    private void pasteUidInto(EditText uidEt) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null
                || cm.getPrimaryClip().getItemCount() == 0) {
            Toast.makeText(this, R.string.hce_paste_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        String no = extractCardNo(text == null ? "" : text.toString());
        if (no == null) {
            Toast.makeText(this, R.string.hce_paste_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        uidEt.setText(no);
        uidEt.setSelection(no.length());
        if (addStatusRow != null) {
            addStatusRow.setVisibility(View.GONE);
        }
    }

    static String extractCardNo(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        Matcher grouped = UID_GROUP_PATTERN.matcher(trimmed);
        if (grouped.find()) {
            String hex = grouped.group(1).replaceAll("[^0-9A-Fa-f]", "")
                    .toUpperCase(Locale.ROOT);
            if (hex.length() == 8) {
                return hex;
            }
        }
        Matcher plain = UID_PATTERN.matcher(trimmed);
        if (plain.find()) {
            return plain.group(1).toUpperCase(Locale.ROOT);
        }
        String hex = trimmed.replaceAll("(?i)[^0-9a-f]", "").toUpperCase(Locale.ROOT);
        return hex.length() == 8 ? hex : null;
    }

    // =====================================================================================
    // 编辑 / 删除 / 复制公钥
    // =====================================================================================

    private void showEditDialog(final CredentialStore.Card card) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(18), dp(20), dp(14));

        TextView title = new TextView(this);
        title.setText(R.string.hce_edit_title_new);
        title.setTextSize(19f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(color(R.color.hce_text_primary));
        box.addView(title);

        box.addView(makeFieldLabel(R.string.hce_add_name_label));
        final EditText nameEt = new EditText(this);
        styleInput(nameEt, getString(R.string.hce_add_name_hint_new));
        nameEt.setFilters(new InputFilter[] { new InputFilter.LengthFilter(24) });
        nameEt.setText(card.name);
        box.addView(nameEt);

        box.addView(makeFieldLabel(R.string.hce_uid_label));
        final EditText noEt = new EditText(this);
        styleInput(noEt, getString(R.string.hce_uid_hint));
        noEt.setFilters(new InputFilter[] {
                new InputFilter.LengthFilter(8), new InputFilter.AllCaps(),
        });
        noEt.setKeyListener(DigitsKeyListener.getInstance("0123456789ABCDEFabcdef"));
        noEt.setTypeface(Typeface.MONOSPACE);
        noEt.setLetterSpacing(0.08f);
        noEt.setText(card.cardNo);
        box.addView(noEt);

        final TextView errorView = new TextView(this);
        errorView.setTextSize(12.5f);
        errorView.setTextColor(color(R.color.hce_danger));
        errorView.setPadding(0, dp(8), 0, 0);
        errorView.setVisibility(View.GONE);
        box.addView(errorView);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(14), 0, 0);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(box).create();

        TextView cancelBtn = buildButton(getString(R.string.hce_cancel),
                R.color.hce_outline_button_bg, R.color.hce_text_secondary,
                R.color.hce_card_stroke, 1, 12, 12, 12, 14f);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView saveBtn = buildButton(getString(R.string.hce_save),
                R.color.hce_accent, R.color.hce_on_accent, 0, 0, 12, 14, 12, 14f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        slp.leftMargin = dp(10);
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String no = CredentialStore.normalizeCardNo(noEt.getText().toString());
                if (no == null) {
                    errorView.setText(R.string.hce_invalid_card_no);
                    errorView.setVisibility(View.VISIBLE);
                    return;
                }
                if (CredentialStore.updateCard(HceCredentialActivity.this, card.id,
                        nameEt.getText().toString(), no)) {
                    Toast.makeText(HceCredentialActivity.this,
                            R.string.hce_saved, Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    refreshAll();
                } else {
                    errorView.setText(getString(R.string.hce_add_card_dup, no));
                    errorView.setVisibility(View.VISIBLE);
                }
            }
        });
        btnRow.addView(saveBtn, slp);
        box.addView(btnRow);

        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                styleDialogWindow(dialog);
            }
        });
        dialog.show();
    }

    private void confirmDelete(final CredentialStore.Card card) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.hce_delete_card)
                .setMessage(getString(R.string.hce_delete_confirm, card.name))
                .setPositiveButton(R.string.hce_delete_card, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        CredentialStore.deleteCard(HceCredentialActivity.this, card.id);
                        Toast.makeText(HceCredentialActivity.this,
                                R.string.hce_delete_ok, Toast.LENGTH_SHORT).show();
                        refreshAll();
                    }
                })
                .setNegativeButton(R.string.hce_cancel, null)
                .show();
    }

    private void copyPubKey(final CredentialStore.Card card) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String hex = CredentialStore.toHex(
                            CredentialStore.publicKeyRaw(card.alias));
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            ClipboardManager cm = (ClipboardManager)
                                    getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText(
                                        "pubkey_" + card.cardNo, hex));
                            }
                            Toast.makeText(HceCredentialActivity.this,
                                    getString(R.string.hce_copied) + "（" + card.cardNo + "）",
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(HceCredentialActivity.this,
                                    "Copy failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void exportRegistrationPackage(final CredentialStore.Card card) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Context ctx = getApplicationContext();
                    final String keyId = CredentialStore.keyIdHex(ctx, card);
                    final String pubKey = CredentialStore.toHex(
                            CredentialStore.publicKeyRaw(card.alias));
                    final String json = HceRegistration.buildPackage(
                            card.name, card.cardNo, keyId, pubKey,
                            HceRegistration.nowIso8601(),
                            HceRegistration.defaultValidUntil());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            showRegistrationDialog(card, keyId, json);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            Toast.makeText(HceCredentialActivity.this,
                                    getString(R.string.hce_export_failed,
                                            String.valueOf(e.getMessage())),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void showRegistrationDialog(final CredentialStore.Card card,
                                        String keyId, final String json) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(6));

        TextView subtitle = new TextView(this);
        subtitle.setText(getString(R.string.hce_export_subtitle)
                + "\n" + card.name + " · " + card.cardNo);
        subtitle.setTextSize(12.5f);
        subtitle.setTextColor(color(R.color.hce_text_secondary));
        box.addView(subtitle);

        TextView meta = new TextView(this);
        meta.setText(getString(R.string.hce_export_keyid, keyId));
        meta.setTextSize(11.5f);
        meta.setTypeface(Typeface.MONOSPACE);
        meta.setTextColor(color(R.color.hce_text_secondary));
        meta.setPadding(0, dp(6), 0, dp(8));
        box.addView(meta);

        ScrollView scroll = new ScrollView(this);
        TextView jsonView = new TextView(this);
        jsonView.setText(json);
        jsonView.setTextSize(11.5f);
        jsonView.setTypeface(Typeface.MONOSPACE);
        jsonView.setTextColor(color(R.color.hce_text_primary));
        jsonView.setTextIsSelectable(true);
        jsonView.setPadding(dp(10), dp(10), dp(10), dp(10));
        jsonView.setBackground(roundRect(color(R.color.hce_input_bg),
                color(R.color.hce_card_stroke), dp(1), dp(10)));
        scroll.addView(jsonView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(210));
        box.addView(scroll, slp);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.hce_export_title)
                .setView(box)
                .setPositiveButton(R.string.hce_export_share, null)
                .setNeutralButton(R.string.hce_export_copy_json, null)
                .setNegativeButton(R.string.hce_close, null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                styleDialogWindow(dialog);
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                exportAndShareRegistration(card, json);
                            }
                        });
                dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                ClipboardManager cm = (ClipboardManager)
                                        getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText(
                                            "HCE读头登记-" + card.cardNo, json));
                                }
                                Toast.makeText(HceCredentialActivity.this,
                                        R.string.hce_export_copied,
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
            }
        });
        dialog.show();
    }

    private void exportAndShareRegistration(final CredentialStore.Card card, final String json) {
        final File file;
        try {
            File base = getExternalFilesDir(null);
            if (base == null) base = getFilesDir();
            File dir = new File(base, "hce_exports");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("cannot create hce_exports");
            }
            file = new File(dir, "HCE读头登记-" + card.cardNo + ".json");
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.hce_export_failed,
                    String.valueOf(e.getMessage())), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, getString(R.string.hce_export_saved,
                file.getAbsolutePath()), Toast.LENGTH_LONG).show();
        try {
            Uri uri = FileProvider.getUriForFile(this,
                    getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/json");
            send.putExtra(Intent.EXTRA_SUBJECT, "HCE读头登记-" + card.cardNo);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_TEXT, json);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,
                    getString(R.string.hce_export_share_title)));
        } catch (Exception e) {
            // 分享面板不可用不影响文件已导出，路径已通过 Toast 提示。
            Toast.makeText(this, R.string.hce_share_unavailable,
                    Toast.LENGTH_SHORT).show();
        }
    }

    // =====================================================================================
    // UI 小部件
    // =====================================================================================

    private TextView makeFieldLabel(int textRes) {
        TextView tv = new TextView(this);
        tv.setText(textRes);
        tv.setTextSize(12f);
        tv.setTextColor(color(R.color.hce_text_secondary));
        tv.setPadding(0, dp(8), 0, dp(5));
        return tv;
    }

    private void styleInput(EditText et, String hint) {
        et.setHint(hint);
        et.setHintTextColor(color(R.color.hce_input_hint));
        et.setTextColor(color(R.color.hce_text_primary));
        et.setTextSize(15f);
        et.setSingleLine(true);
        et.setPadding(dp(12), dp(11), dp(12), dp(11));
        et.setBackground(rippleBackground(color(R.color.hce_input_bg),
                color(R.color.hce_input_stroke), dp(1), dp(12), false));
    }

    private TextView buildButton(String text, int bgColorRes, int textColorRes,
                                 int strokeColorRes, int strokeWidthDp, int radiusDp,
                                 int padH, int padV, float textSizeSp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(textSizeSp);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(color(textColorRes));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        int strokeColor = strokeColorRes == 0 ? 0 : color(strokeColorRes);
        tv.setBackground(rippleBackground(color(bgColorRes), strokeColor,
                strokeWidthDp > 0 ? dp(strokeWidthDp) : 0, dp(radiusDp), false));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setMinHeight(dp(40));
        tv.setSingleLine(true);
        return tv;
    }

    private GradientDrawable roundRect(int fill, int stroke, int strokeWidth, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(radius);
        if (strokeWidth > 0) {
            g.setStroke(strokeWidth, stroke);
        }
        return g;
    }

    private Drawable rippleBackground(int fill, int stroke, int strokeWidth,
                                      float radius, boolean oval) {
        GradientDrawable content = new GradientDrawable();
        content.setShape(oval ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        content.setColor(fill);
        content.setCornerRadius(radius);
        if (strokeWidth > 0) {
            content.setStroke(strokeWidth, stroke);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(oval ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
            mask.setColor(0xFFFFFFFF);
            mask.setCornerRadius(radius);
            return new RippleDrawable(ColorStateList.valueOf(color(R.color.hce_ripple)),
                    content, mask);
        }
        return content;
    }

    private void styleDialogWindow(AlertDialog dialog) {
        Window w = dialog.getWindow();
        if (w == null) {
            return;
        }
        w.setBackgroundDrawable(roundRect(color(R.color.hce_card_bg), 0, 0, dp(20)));
        int width = getResources().getDisplayMetrics().widthPixels - dp(32);
        w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 轻量 NFC 感应图标（Canvas 绘制，不依赖矢量图兼容层）。 */
    private static final class NfcGlyphView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float strokeWidth;

        NfcGlyphView(Context context, int colorInt, float sizeDp, float strokeDp) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            strokeWidth = strokeDp * d;
            paint.setColor(colorInt);
            paint.setStrokeWidth(strokeWidth);
            paint.setStrokeCap(Paint.Cap.ROUND);
            setLayoutParams(new LinearLayout.LayoutParams(
                    (int) (sizeDp * d), (int) (sizeDp * d)));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float cx = w * 0.26f;
            float cy = h * 0.5f;
            float maxR = w * 0.64f;
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, strokeWidth * 0.78f, paint);
            paint.setStyle(Paint.Style.STROKE);
            for (int i = 1; i <= 3; i++) {
                float r = maxR * i / 3f;
                RectF rect = new RectF(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(rect, -42f, 84f, false, paint);
            }
        }
    }

    // =====================================================================================
    // 自检
    // =====================================================================================

    private void runSelfTest() {
        selfTestView.setVisibility(View.VISIBLE);
        selfTestView.setText(R.string.hce_selftest_running);
        new Thread(new Runnable() {
            @Override
            public void run() {
                StringBuilder out = new StringBuilder();
                boolean allOk = true;
                try {
                    Context ctx = getApplicationContext();
                    CredentialStore.Card active = CredentialStore.getActiveCard(ctx);
                    if (active == null) {
                        final String result = "APDU self-test: no cards";
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                selfTestView.setText(result);
                            }
                        });
                        return;
                    }
                    byte[] pub = CredentialStore.publicKeyRaw(active.alias);

                    byte[] selectResp = HceProtocol.process(ctx, HceProtocol.selectAidApdu());
                    boolean selectOk = HceProtocol.isSwOk(selectResp) && selectResp.length == 2;
                    out.append("SELECT AID -> ").append(CredentialStore.toHex(selectResp))
                            .append(selectOk ? "  [OK]\n" : "  [FAIL]\n");
                    allOk &= selectOk;

                    byte[] infoResp = HceProtocol.process(ctx, HceProtocol.getInfoApdu());
                    boolean infoOk = HceProtocol.isSwOk(infoResp) && infoResp.length == 15
                            && infoResp[0] == HceProtocol.PROTOCOL_VERSION;
                    out.append("GET INFO  -> ").append(CredentialStore.toHex(infoResp))
                            .append(infoOk ? "  [OK]\n" : "  [FAIL]\n");
                    allOk &= infoOk;

                    byte[] challengeResp =
                            HceProtocol.process(ctx, HceProtocol.challengeApdu(TEST_NONCE));
                    boolean chalOk = HceProtocol.isSwOk(challengeResp) && challengeResp.length >= 15;
                    allOk &= chalOk;
                    if (chalOk) {
                        int dlen = challengeResp.length - 2;
                        int sigLen = challengeResp[12] & 0xFF;
                        boolean lenOk = dlen == 13 + sigLen;
                        byte[] keyId = Arrays.copyOfRange(challengeResp, 0, 8);
                        int counter = ((challengeResp[8] & 0xFF) << 24)
                                | ((challengeResp[9] & 0xFF) << 16)
                                | ((challengeResp[10] & 0xFF) << 8)
                                | (challengeResp[11] & 0xFF);
                        byte[] sig = Arrays.copyOfRange(challengeResp, 13, 13 + sigLen);
                        boolean sigOk = verifySignature(pub, TEST_NONCE, keyId, counter, sig);
                        out.append("CHALLENGE -> len=").append(challengeResp.length)
                                .append(", keyId=").append(CredentialStore.toHex(keyId))
                                .append(", counter=").append(counter)
                                .append(", sigLen=").append(sigLen)
                                .append(lenOk && sigOk ? "  [sig OK]\n" : "  [FAIL]\n");
                        allOk &= lenOk && sigOk;
                    } else {
                        out.append("CHALLENGE -> ").append(CredentialStore.toHex(challengeResp))
                                .append("  [FAIL]\n");
                    }

                    // NDEF Type 4 Tag 只读模拟自检：选择 AID -> 读 CC -> 选择 NDEF 文件 -> 分块读完整消息
                    NdefEmulator ndef = new NdefEmulator();
                    byte[] ndefSelResp = ndef.process(ctx, NdefEmulator.selectAidApdu());
                    boolean ndefOk = HceProtocol.isSwOk(ndefSelResp) && ndefSelResp.length == 2;
                    String ndefDetail;
                    if (ndefOk) {
                        byte[] ccSelResp = ndef.process(ctx, new byte[] {
                                0x00, (byte) 0xA4, 0x00, 0x0C, 0x02, (byte) 0xE1, 0x03 });
                        byte[] ccResp = ndef.process(ctx, NdefEmulator.readBinaryApdu(0, 15));
                        boolean ccOk = HceProtocol.isSwOk(ccSelResp) && HceProtocol.isSwOk(ccResp)
                                && ccResp.length == 17 && (ccResp[0] & 0xFF) == 0x00
                                && (ccResp[1] & 0xFF) == 0x0F;
                        byte[] ndefFileSelResp = ndef.process(ctx, new byte[] {
                                0x00, (byte) 0xA4, 0x00, 0x0C, 0x02, (byte) 0xE1, 0x04 });
                        byte[] nlenResp = ndef.process(ctx, NdefEmulator.readBinaryApdu(0, 2));
                        boolean nlenOk = HceProtocol.isSwOk(ndefFileSelResp)
                                && HceProtocol.isSwOk(nlenResp) && nlenResp.length == 4;
                        int nlen = nlenOk ? (((nlenResp[0] & 0xFF) << 8) | (nlenResp[1] & 0xFF)) : 0;
                        boolean readOk = nlenOk && nlen > 0 && nlen <= 253;
                        ByteArrayOutputStream msgBuf = new ByteArrayOutputStream();
                        int off = 2;
                        while (readOk && off < 2 + nlen) {
                            int chunk = Math.min(0x3B, 2 + nlen - off);
                            byte[] part = ndef.process(ctx, NdefEmulator.readBinaryApdu(off, chunk));
                            if (!HceProtocol.isSwOk(part) || part.length <= 2) {
                                readOk = false;
                                break;
                            }
                            int dataLen = part.length - 2;
                            msgBuf.write(part, 0, dataLen);
                            off += dataLen;
                        }
                        byte[] defMsg = msgBuf.toByteArray();
                        String defText = new String(defMsg, StandardCharsets.UTF_8);
                        boolean msgOk = readOk && defMsg.length == nlen && defMsg.length >= 7
                                && (defMsg[0] & 0xFF) == 0xD1 && defMsg[3] == 'T'
                                && defText.contains(active.cardNo);
                        ndefOk = ccOk && nlenOk && msgOk;
                        ndefDetail = "len=" + nlen + ", cardNo="
                                + (defText.contains(active.cardNo) ? "OK" : "MISSING");
                    } else {
                        ndefDetail = "select failed";
                    }
                    out.append("NDEF      -> ").append(ndefDetail)
                            .append(ndefOk ? "  [OK]\n" : "  [FAIL]\n");
                    allOk &= ndefOk;

                    out.insert(0, "APDU self-test [" + active.name + " / " + active.cardNo
                            + "]: " + (allOk ? "ALL PASS" : "FAILED") + "\n");
                    out.append("nonce: ").append(CredentialStore.toHex(TEST_NONCE)).append('\n');
                } catch (Exception e) {
                    out.append("Self-test error: ").append(e.getClass().getSimpleName())
                            .append(": ").append(e.getMessage());
                }
                final String result = out.toString();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        selfTestView.setVisibility(View.VISIBLE);
                        selfTestView.setText(result);
                        refreshAll();
                    }
                });
            }
        }).start();
    }

    private static boolean verifySignature(byte[] pub, byte[] nonce, byte[] keyId,
                                           int counter, byte[] sig) throws Exception {
        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(pub, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(pub, 33, 65));
        PublicKey pk = KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(new ECPoint(x, y), ecSpec));

        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(pk);
        verifier.update(CredentialStore.DOMAIN.getBytes(StandardCharsets.US_ASCII));
        verifier.update(nonce);
        verifier.update(keyId);
        verifier.update(new byte[] {
                (byte) (counter >>> 24), (byte) (counter >>> 16),
                (byte) (counter >>> 8), (byte) counter,
        });
        return verifier.verify(sig);
    }
}