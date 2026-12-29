package com.example.hceaccess;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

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
import java.util.Arrays;

/**
 * 极简演示界面：显示卡号、keyId、公钥（给读头用户表登记用），可修改绑定卡号，
 * 并提供不依赖读头硬件的"签名自检 / APDU 自检"。
 */
public class MainActivity extends Activity {

    private static final byte[] TEST_NONCE = new byte[] {
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
            0x08, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F,
    };

    private TextView infoView;
    private TextView selfTestView;
    private EditText cardNoInput;
    private NfcAdapter nfcAdapter;
    private boolean readingCard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextSize(20f);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText(getString(R.string.main_hint));
        hint.setPadding(0, pad / 2, 0, pad);
        root.addView(hint);

        infoView = new TextView(this);
        infoView.setTextSize(13f);
        infoView.setTextIsSelectable(true);
        infoView.setPadding(0, 0, 0, pad);
        root.addView(infoView);

        TextView cardLabel = new TextView(this);
        cardLabel.setText(getString(R.string.card_no_label));
        root.addView(cardLabel);

        cardNoInput = new EditText(this);
        cardNoInput.setFilters(new InputFilter[] { new InputFilter.LengthFilter(8) });
        cardNoInput.setHint(CredentialStore.DEFAULT_CARD_NO);
        root.addView(cardNoInput);

        Button saveBtn = new Button(this);
        saveBtn.setText(getString(R.string.save_card_no));
        saveBtn.setOnClickListener(v -> {
            if (CredentialStore.setCardNo(this, cardNoInput.getText().toString())) {
                Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
                refreshInfo();
            } else {
                Toast.makeText(this, R.string.invalid_card_no, Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(saveBtn);

        Button copyBtn = new Button(this);
        copyBtn.setText(getString(R.string.copy_pubkey));
        copyBtn.setOnClickListener(v -> copyPubKey());
        root.addView(copyBtn);

        Button readCardBtn = new Button(this);
        readCardBtn.setText(getString(R.string.read_card));
        readCardBtn.setOnClickListener(v -> startUidRead());
        root.addView(readCardBtn);

        Button selfTestBtn = new Button(this);
        selfTestBtn.setText(getString(R.string.self_test));
        selfTestBtn.setOnClickListener(v -> runSelfTest());
        root.addView(selfTestBtn);

        selfTestView = new TextView(this);
        selfTestView.setTextSize(12f);
        selfTestView.setTextIsSelectable(true);
        selfTestView.setPadding(0, pad, 0, 0);
        root.addView(selfTestView);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        cardNoInput.setText(CredentialStore.getCardNo(this));
        refreshInfo();
    }

    private void refreshInfo() {
        infoView.setText(getString(R.string.loading));
        new Thread(() -> {
            String text;
            try {
                byte[] pub = CredentialStore.publicKeyRaw();
                CredentialStore.Info info = CredentialStore.getInfo(getApplicationContext());
                StringBuilder sb = new StringBuilder();
                sb.append("卡号（绑定 UID）: ")
                        .append(CredentialStore.getCardNo(getApplicationContext())).append('\n');
                sb.append("协议版本: ").append(HceProtocol.PROTOCOL_VERSION).append('\n');
                sb.append("AID: ").append(CredentialStore.toHex(HceProtocol.AID)).append('\n');
                sb.append("keyId: ").append(CredentialStore.toHex(info.keyId)).append('\n');
                sb.append("counter: ").append(info.counter).append('\n');
                sb.append('\n');
                sb.append("公钥（未压缩 65 字节，登记到读头用户表）:\n");
                sb.append(CredentialStore.toHex(pub));
                text = sb.toString();
            } catch (Exception e) {
                text = "初始化失败: " + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            final String result = text;
            runOnUiThread(() -> infoView.setText(result));
        }).start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (readingCard && nfcAdapter != null) {
            nfcAdapter.disableReaderMode(this);
        }
        readingCard = false;
    }

    /** 参考 MCT 的读卡思路，但用现代 enableReaderMode：只读 UID，不需要任何扇区密钥。 */
    private void startUidRead() {
        if (nfcAdapter == null) {
            nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        }
        if (nfcAdapter == null || !nfcAdapter.isEnabled()) {
            Toast.makeText(this, R.string.nfc_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        readingCard = true;
        selfTestView.setText(getString(R.string.read_card_prompt));
        nfcAdapter.enableReaderMode(this,
                tag -> runOnUiThread(() -> onCardRead(tag)),
                NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                null);
    }

    private void onCardRead(Tag tag) {
        if (!readingCard) return;
        readingCard = false;
        if (nfcAdapter != null) nfcAdapter.disableReaderMode(this);

        byte[] uid = tag.getId();
        if (uid == null || uid.length != 4) {
            String bad = uid == null ? "null" : CredentialStore.toHex(uid);
            selfTestView.setText(getString(R.string.read_card_bad) + " (" + bad + ")");
            Toast.makeText(this, R.string.read_card_bad, Toast.LENGTH_SHORT).show();
            return;
        }
        String hex = CredentialStore.toHex(uid);
        CredentialStore.setCardNo(this, hex);
        cardNoInput.setText(hex);
        refreshInfo();
        String msg = getString(R.string.read_card_ok, hex);
        selfTestView.setText(msg);
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /**
     * 不依赖读头：直接按 HCE 服务的同一套代码走 3 条 APDU，并在本机验证返回的签名。
     * 验证通过 = 协议解析、Keystore 签名、响应格式全部正确。
     */
    private void runSelfTest() {
        selfTestView.setText("自检中…");
        new Thread(() -> {
            StringBuilder out = new StringBuilder();
            boolean allOk = true;
            try {
                Context ctx = getApplicationContext();
                byte[] pub = CredentialStore.publicKeyRaw();

                // 1) SELECT AID
                byte[] selectResp = HceProtocol.process(ctx, HceProtocol.selectAidApdu());
                boolean selectOk = HceProtocol.isSwOk(selectResp) && selectResp.length == 2;
                out.append("SELECT AID -> ").append(CredentialStore.toHex(selectResp))
                        .append(selectOk ? "  [OK]\n" : "  [FAIL]\n");
                allOk &= selectOk;

                // 2) GET INFO
                byte[] infoResp = HceProtocol.process(ctx, HceProtocol.getInfoApdu());
                boolean infoOk = HceProtocol.isSwOk(infoResp) && infoResp.length == 15
                        && infoResp[0] == HceProtocol.PROTOCOL_VERSION;
                out.append("GET INFO  -> ").append(CredentialStore.toHex(infoResp))
                        .append(infoOk ? "  [OK]\n" : "  [FAIL]\n");
                allOk &= infoOk;

                // 3) CHALLENGE（真实调用签名路径，返回 DER 签名）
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
                            .append(lenOk && sigOk ? "  [验签 OK]\n" : "  [FAIL]\n");
                    allOk &= lenOk && sigOk;
                } else {
                    out.append("CHALLENGE -> ").append(CredentialStore.toHex(challengeResp))
                            .append("  [FAIL]\n");
                }
                out.insert(0, "APDU 自检: " + (allOk ? "全部通过" : "存在失败") + "\n");
                out.append("自检 nonce: ").append(CredentialStore.toHex(TEST_NONCE)).append('\n');
            } catch (Exception e) {
                out.append("自检异常: ").append(e.getClass().getSimpleName())
                        .append(": ").append(e.getMessage());
            }
            final String result = out.toString();
            runOnUiThread(() -> {
                selfTestView.setText(result);
                refreshInfo();
            });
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

    private void copyPubKey() {
        try {
            String hex = CredentialStore.toHex(CredentialStore.publicKeyRaw());
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("pubkey", hex));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "复制失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}