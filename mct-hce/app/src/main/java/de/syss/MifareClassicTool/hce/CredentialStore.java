package de.syss.MifareClassicTool.hce;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 多卡片凭证存储：每张卡片拥有独立的 AndroidKeyStore EC P-256 密钥、keyId、计数器和绑定卡号；
 * 当前选中的卡片（active）用于 HCE 应答。所有关键方法 synchronized 串行化，保证签名 + 计数器写入原子完成。
 *
 * 旧版单卡数据（prefs: card_no / counter + keystore alias hce_access_key_v1）首次读取时自动迁移为一张“默认门禁卡”，
 * 复用原密钥，keyId 不变。
 */
final class CredentialStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String LEGACY_ALIAS = "hce_access_key_v1";
    private static final String PREFS = "hce_access";

    private static final String PREF_LEGACY_CARD_NO = "card_no";
    private static final String PREF_LEGACY_COUNTER = "counter";

    // 多卡片存储（v2）
    private static final String PREF_IDS = "cards_v2_ids";
    private static final String PREF_ACTIVE = "cards_v2_active";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_CARD_NO = "cardno";
    private static final String FIELD_ALIAS = "alias";
    private static final String FIELD_COUNTER = "counter";

    static final String DEFAULT_CARD_NO = "4B65BB0E";
    static final String DOMAIN = "HCE-ACCESS-V1";

    static final class SignResult {
        final byte[] keyId;
        final int counter;
        final byte[] signatureDer;

        SignResult(byte[] keyId, int counter, byte[] signatureDer) {
            this.keyId = keyId;
            this.counter = counter;
            this.signatureDer = signatureDer;
        }
    }

    static final class Info {
        final byte[] keyId;
        final int counter;

        Info(byte[] keyId, int counter) {
            this.keyId = keyId;
            this.counter = counter;
        }
    }

    static final class Card {
        final String id;
        final String name;
        final String cardNo;
        final String alias;
        final int counter;

        Card(String id, String name, String cardNo, String alias, int counter) {
            this.id = id;
            this.name = name;
            this.cardNo = cardNo;
            this.alias = alias;
            this.counter = counter;
        }
    }

    private CredentialStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String fieldKey(String id, String field) {
        return "c_" + id + "_" + field;
    }

    static String normalizeCardNo(String value) {
        if (value == null) return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("^[0-9A-F]{8}$") ? normalized : null;
    }

    /** 旧单卡数据迁移：首次访问时把旧 card_no / counter / 旧密钥别名为一张卡片，保持原 keyId。 */
    private static synchronized void ensureMigrated(Context context) {
        SharedPreferences p = prefs(context);
        if (p.contains(PREF_IDS)) return;
        String oldNo = normalizeCardNo(p.getString(PREF_LEGACY_CARD_NO, DEFAULT_CARD_NO));
        if (oldNo == null) oldNo = DEFAULT_CARD_NO;
        int oldCounter = p.getInt(PREF_LEGACY_COUNTER, 0);
        String id = "legacy";
        p.edit()
                .putString(PREF_IDS, id)
                .putString(fieldKey(id, FIELD_NAME), "默认门禁卡")
                .putString(fieldKey(id, FIELD_CARD_NO), oldNo)
                .putString(fieldKey(id, FIELD_ALIAS), LEGACY_ALIAS)
                .putInt(fieldKey(id, FIELD_COUNTER), oldCounter)
                .putString(PREF_ACTIVE, id)
                .commit();
    }

    static synchronized List<Card> listCards(Context context) {
        ensureMigrated(context);
        SharedPreferences p = prefs(context);
        List<Card> cards = new ArrayList<>();
        String raw = p.getString(PREF_IDS, "");
        if (raw == null) raw = "";
        for (String id : raw.split(",")) {
            if (id.isEmpty()) continue;
            String alias = p.getString(fieldKey(id, FIELD_ALIAS), null);
            String cardNo = p.getString(fieldKey(id, FIELD_CARD_NO), null);
            if (alias == null || cardNo == null) continue;
            String name = p.getString(fieldKey(id, FIELD_NAME), "门禁卡");
            int counter = p.getInt(fieldKey(id, FIELD_COUNTER), 0);
            cards.add(new Card(id, name, cardNo, alias, counter));
        }
        return cards;
    }

    static synchronized Card getActiveCard(Context context) {
        List<Card> cards = listCards(context);
        if (cards.isEmpty()) return null;
        SharedPreferences p = prefs(context);
        String activeId = p.getString(PREF_ACTIVE, null);
        for (Card c : cards) {
            if (c.id.equals(activeId)) return c;
        }
        Card first = cards.get(0);
        p.edit().putString(PREF_ACTIVE, first.id).apply();
        return first;
    }

    static synchronized boolean setActiveCard(Context context, String id) {
        for (Card c : listCards(context)) {
            if (c.id.equals(id)) {
                prefs(context).edit().putString(PREF_ACTIVE, id).apply();
                return true;
            }
        }
        return false;
    }

    static synchronized Card findByCardNo(Context context, String cardNo) {
        String normalized = normalizeCardNo(cardNo);
        if (normalized == null) return null;
        for (Card c : listCards(context)) {
            if (c.cardNo.equals(normalized)) return c;
        }
        return null;
    }

    /**
     * 添加一张卡片：分配独立 keystore 别名并立即生成 EC P-256 密钥；卡号非法或重复返回 null。
     */
    static synchronized Card addCard(Context context, String name, String cardNo) throws Exception {
        ensureMigrated(context);
        final String normalized = normalizeCardNo(cardNo);
        if (normalized == null) return null;
        for (Card c : listCards(context)) {
            if (c.cardNo.equals(normalized)) return null;
        }
        SharedPreferences p = prefs(context);
        String ids = p.getString(PREF_IDS, "");
        int nextIndex = listCards(context).size() + 1;
        String id = "k" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String alias = "hce_key_" + id;
        // 先生成密钥，失败则不做任何持久化
        ensureKey(alias);

        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) cleanName = "门禁卡 " + nextIndex;
        String newIds = (ids == null || ids.isEmpty()) ? id : ids + "," + id;
        SharedPreferences.Editor ed = p.edit()
                .putString(PREF_IDS, newIds)
                .putString(fieldKey(id, FIELD_NAME), cleanName)
                .putString(fieldKey(id, FIELD_CARD_NO), normalized)
                .putString(fieldKey(id, FIELD_ALIAS), alias)
                .putInt(fieldKey(id, FIELD_COUNTER), 0);
        if (p.getString(PREF_ACTIVE, null) == null) {
            ed.putString(PREF_ACTIVE, id);
        }
        ed.commit();
        return new Card(id, cleanName, normalized, alias, 0);
    }

    /** 修改卡片名称/卡号；卡号非法或与其他卡片重复返回 false。 */
    static synchronized boolean updateCard(Context context, String id, String name, String cardNo) {
        String normalized = normalizeCardNo(cardNo);
        if (normalized == null) return false;
        boolean exists = false;
        for (Card c : listCards(context)) {
            if (c.id.equals(id)) {
                exists = true;
            } else if (c.cardNo.equals(normalized)) {
                return false;
            }
        }
        if (!exists) return false;
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) cleanName = "门禁卡";
        prefs(context).edit()
                .putString(fieldKey(id, FIELD_NAME), cleanName)
                .putString(fieldKey(id, FIELD_CARD_NO), normalized)
                .apply();
        return true;
    }

    /** 删除卡片，同时从 AndroidKeyStore 删除其私钥；若删的是当前卡，则自动切到剩余第一张。 */
    static synchronized void deleteCard(Context context, String id) {
        ensureMigrated(context);
        SharedPreferences p = prefs(context);
        List<Card> cards = listCards(context);
        Card target = null;
        List<String> remainingIds = new ArrayList<>();
        for (Card c : cards) {
            if (c.id.equals(id)) {
                target = c;
            } else {
                remainingIds.add(c.id);
            }
        }
        if (target == null) return;
        StringBuilder sb = new StringBuilder();
        for (String rid : remainingIds) {
            if (sb.length() > 0) sb.append(',');
            sb.append(rid);
        }
        SharedPreferences.Editor ed = p.edit()
                .putString(PREF_IDS, sb.toString())
                .remove(fieldKey(id, FIELD_NAME))
                .remove(fieldKey(id, FIELD_CARD_NO))
                .remove(fieldKey(id, FIELD_ALIAS))
                .remove(fieldKey(id, FIELD_COUNTER));
        if (id.equals(p.getString(PREF_ACTIVE, null))) {
            if (remainingIds.isEmpty()) {
                ed.remove(PREF_ACTIVE);
            } else {
                ed.putString(PREF_ACTIVE, remainingIds.get(0));
            }
        }
        ed.commit();
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(target.alias)) ks.deleteEntry(target.alias);
        } catch (Exception ignored) {
        }
    }

    /** 获取指定 keystore 别名的私钥；不存在时生成 EC P-256 密钥（私钥不可导出）。 */
    private static synchronized PrivateKey ensureKey(String alias) throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(alias, null);
        if (entry instanceof KeyStore.PrivateKeyEntry) {
            return ((KeyStore.PrivateKeyEntry) entry).getPrivateKey();
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_EC, KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build();
        kpg.initialize(spec);
        return kpg.generateKeyPair().getPrivate();
    }

    /** 未压缩公钥：0x04 || X(32) || Y(32)，共 65 字节，用于登记到读头用户表。 */
    static synchronized byte[] publicKeyRaw(String alias) throws Exception {
        ensureKey(alias);
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        ECPublicKey ecPub = (ECPublicKey) cert.getPublicKey();
        byte[] out = new byte[65];
        out[0] = 0x04;
        System.arraycopy(toFixed32(ecPub.getW().getAffineX()), 0, out, 1, 32);
        System.arraycopy(toFixed32(ecPub.getW().getAffineY()), 0, out, 33, 32);
        return out;
    }

    /** keyId = SHA-256(pubKeyRaw) 前 8 字节。 */
    static synchronized byte[] keyId(String alias) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKeyRaw(alias));
        byte[] out = new byte[8];
        System.arraycopy(digest, 0, out, 0, 8);
        return out;
    }

    static synchronized Info getInfo(Context context) throws Exception {
        Card card = getActiveCard(context);
        if (card == null) throw new IllegalStateException("no active card");
        return new Info(keyId(card.alias), card.counter);
    }

    /**
     * 对 challenge 签名（使用当前选中卡片的私钥）：
     *   message = "HCE-ACCESS-V1" || nonce(16) || keyId(8) || counter(4, big-endian)
     *   SHA256withECDSA，返回 DER 编码签名。
     */
    static synchronized SignResult signChallenge(Context context, byte[] nonce) throws Exception {
        Card card = getActiveCard(context);
        if (card == null) throw new IllegalStateException("no active card");
        PrivateKey priv = ensureKey(card.alias);
        byte[] keyId = keyId(card.alias);
        SharedPreferences p = prefs(context);
        String counterKey = fieldKey(card.id, FIELD_COUNTER);
        int counter = p.getInt(counterKey, 0) + 1;
        byte[] counterBytes = new byte[] {
                (byte) (counter >>> 24),
                (byte) (counter >>> 16),
                (byte) (counter >>> 8),
                (byte) counter,
        };
        // 先落盘再签名，保证每次签名都有唯一 counter
        p.edit().putInt(counterKey, counter).commit();

        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(priv);
        signer.update(DOMAIN.getBytes(StandardCharsets.US_ASCII));
        signer.update(nonce);
        signer.update(keyId);
        signer.update(counterBytes);
        return new SignResult(keyId, counter, signer.sign());
    }

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] toFixed32(BigInteger value) {
        byte[] src = value.toByteArray();
        byte[] out = new byte[32];
        int copyLen = Math.min(src.length, 32);
        System.arraycopy(src, src.length - copyLen, out, 32 - copyLen, copyLen);
        return out;
    }
}