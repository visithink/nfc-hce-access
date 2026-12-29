package com.example.hceaccess;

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
import java.util.Locale;

/**
 * Keystore 密钥、公钥指纹、计数器与卡号绑定。
 * 所有关键方法用 synchronized 串行化：签名 + 计数器写入必须原子完成。
 */
final class CredentialStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "hce_access_key_v1";
    private static final String PREFS = "hce_access";
    private static final String PREF_CARD_NO = "card_no";
    private static final String PREF_COUNTER = "counter";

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

    private CredentialStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 首次调用时在 AndroidKeyStore 里生成 EC P-256 密钥；私钥不可导出。 */
    private static synchronized PrivateKey ensureKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(ALIAS, null);
        if (entry instanceof KeyStore.PrivateKeyEntry) {
            return ((KeyStore.PrivateKeyEntry) entry).getPrivateKey();
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_EC, KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build();
        kpg.initialize(spec);
        return kpg.generateKeyPair().getPrivate();
    }

    /** 未压缩公钥：0x04 || X(32) || Y(32)，共 65 字节，用于登记到读头用户表。 */
    static synchronized byte[] publicKeyRaw() throws Exception {
        ensureKey();
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
        ECPublicKey ecPub = (ECPublicKey) cert.getPublicKey();
        byte[] out = new byte[65];
        out[0] = 0x04;
        System.arraycopy(toFixed32(ecPub.getW().getAffineX()), 0, out, 1, 32);
        System.arraycopy(toFixed32(ecPub.getW().getAffineY()), 0, out, 33, 32);
        return out;
    }

    /** keyId = SHA-256(pubKeyRaw) 前 8 字节。 */
    static synchronized byte[] keyId() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKeyRaw());
        byte[] out = new byte[8];
        System.arraycopy(digest, 0, out, 0, 8);
        return out;
    }

    static synchronized Info getInfo(Context context) throws Exception {
        return new Info(keyId(), prefs(context).getInt(PREF_COUNTER, 0));
    }

    /**
     * 对 challenge 签名：
     *   message = "HCE-ACCESS-V1" || nonce(16) || keyId(8) || counter(4, big-endian)
     *   SHA256withECDSA，返回 DER 编码签名。
     */
    static synchronized SignResult signChallenge(Context context, byte[] nonce) throws Exception {
        PrivateKey priv = ensureKey();
        byte[] keyId = keyId();
        SharedPreferences p = prefs(context);
        int counter = p.getInt(PREF_COUNTER, 0) + 1;
        byte[] counterBytes = new byte[] {
                (byte) (counter >>> 24),
                (byte) (counter >>> 16),
                (byte) (counter >>> 8),
                (byte) counter,
        };
        // 先落盘再签名，保证每次签名都有唯一 counter
        p.edit().putInt(PREF_COUNTER, counter).commit();

        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(priv);
        signer.update(DOMAIN.getBytes(StandardCharsets.US_ASCII));
        signer.update(nonce);
        signer.update(keyId);
        signer.update(counterBytes);
        return new SignResult(keyId, counter, signer.sign());
    }

    static String getCardNo(Context context) {
        String value = prefs(context).getString(PREF_CARD_NO, DEFAULT_CARD_NO);
        return value != null ? value : DEFAULT_CARD_NO;
    }

    static boolean setCardNo(Context context, String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("^[0-9A-F]{8}$")) return false;
        prefs(context).edit().putString(PREF_CARD_NO, normalized).apply();
        return true;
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