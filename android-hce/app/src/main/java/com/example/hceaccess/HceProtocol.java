package com.example.hceaccess;

import android.app.KeyguardManager;
import android.content.Context;
import android.util.Log;

/**
 * HCE APDU 协议处理（与 HostApduService 解耦，便于在 App 内和 PC 端做协议自检）。
 *
 * APDU 协议（详见 docs/protocol.md）：
 *   1) SELECT AID : 00 A4 04 00 08 F057454947414E47 00   -> 90 00
 *   2) GET INFO   : 80 20 00 00 00                       -> 01 || keyId(8) || counter(4) || 90 00
 *   3) CHALLENGE  : 80 10 00 00 10 <nonce 16B> 00        -> keyId(8) || counter(4) || sigLen(1) || DER(sig) || 90 00
 */
final class HceProtocol {
    private static final String TAG = "HceProtocol";

    static final byte PROTOCOL_VERSION = 0x01;

    /** 8 字节自定义非支付 AID：F0 + ASCII("WEIGANG") */
    static final byte[] AID = new byte[] {
            (byte) 0xF0, 0x57, 0x45, 0x49, 0x47, 0x41, 0x4E, 0x47,
    };
    static final int NONCE_LEN = 16;

    static final byte[] SW_OK = new byte[] { (byte) 0x90, 0x00 };
    static final byte[] SW_SECURITY = new byte[] { 0x69, (byte) 0x82 };
    static final byte[] SW_NOT_FOUND = new byte[] { 0x6A, (byte) 0x82 };
    static final byte[] SW_WRONG_LENGTH = new byte[] { 0x67, 0x00 };
    static final byte[] SW_WRONG_P1P2 = new byte[] { 0x6A, (byte) 0x86 };
    static final byte[] SW_INS_NOT_SUPPORTED = new byte[] { 0x6D, 0x00 };
    static final byte[] SW_UNKNOWN = new byte[] { 0x6F, 0x00 };

    private HceProtocol() {
    }

    static byte[] process(Context context, byte[] apdu) {
        if (apdu == null || apdu.length < 4) return SW_WRONG_LENGTH;

        int cla = apdu[0] & 0xFF;
        int ins = apdu[1] & 0xFF;
        int p1 = apdu[2] & 0xFF;
        int p2 = apdu[3] & 0xFF;

        try {
            if (cla == 0x00 && ins == 0xA4) return handleSelect(apdu, p1, p2);
            if (cla == 0x80 && ins == 0x20) return handleGetInfo(context, p1, p2);
            if (cla == 0x80 && ins == 0x10) return handleChallenge(context, apdu, p1, p2);
            return SW_INS_NOT_SUPPORTED;
        } catch (Exception e) {
            Log.e(TAG, "processCommandApdu failed", e);
            return SW_UNKNOWN;
        }
    }

    private static byte[] handleSelect(byte[] apdu, int p1, int p2) {
        if (p1 != 0x04 || p2 != 0x00) return SW_WRONG_P1P2;
        if (apdu.length < 5) return SW_WRONG_LENGTH;
        int lc = apdu[4] & 0xFF;
        if (lc != AID.length || apdu.length < 5 + lc) return SW_WRONG_LENGTH;
        for (int i = 0; i < AID.length; i++) {
            if (apdu[5 + i] != AID[i]) return SW_NOT_FOUND;
        }
        return SW_OK;
    }

    private static byte[] handleGetInfo(Context context, int p1, int p2) throws Exception {
        if (p1 != 0x00 || p2 != 0x00) return SW_WRONG_P1P2;
        CredentialStore.Info info = CredentialStore.getInfo(context);
        byte[] out = new byte[1 + 8 + 4];
        out[0] = PROTOCOL_VERSION;
        System.arraycopy(info.keyId, 0, out, 1, 8);
        putInt(out, 9, info.counter);
        return withStatus(out);
    }

    private static byte[] handleChallenge(Context context, byte[] apdu, int p1, int p2)
            throws Exception {
        if (p1 != 0x00 || p2 != 0x00) return SW_WRONG_P1P2;
        if (apdu.length < 5) return SW_WRONG_LENGTH;
        int lc = apdu[4] & 0xFF;
        if (lc != NONCE_LEN || apdu.length < 5 + lc) return SW_WRONG_LENGTH;

        KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        if (km != null && km.isDeviceLocked()) return SW_SECURITY;

        byte[] nonce = new byte[NONCE_LEN];
        System.arraycopy(apdu, 5, nonce, 0, NONCE_LEN);
        CredentialStore.SignResult result = CredentialStore.signChallenge(context, nonce);
        byte[] sig = result.signatureDer;
        if (sig.length > 127) return SW_UNKNOWN;

        byte[] out = new byte[8 + 4 + 1 + sig.length];
        System.arraycopy(result.keyId, 0, out, 0, 8);
        putInt(out, 8, result.counter);
        out[12] = (byte) sig.length;
        System.arraycopy(sig, 0, out, 13, sig.length);
        return withStatus(out);
    }

    static byte[] selectAidApdu() {
        byte[] apdu = new byte[5 + AID.length + 1];
        apdu[0] = 0x00;
        apdu[1] = (byte) 0xA4;
        apdu[2] = 0x04;
        apdu[3] = 0x00;
        apdu[4] = (byte) AID.length;
        System.arraycopy(AID, 0, apdu, 5, AID.length);
        apdu[apdu.length - 1] = 0x00;
        return apdu;
    }

    static byte[] getInfoApdu() {
        return new byte[] { (byte) 0x80, 0x20, 0x00, 0x00, 0x00 };
    }

    static byte[] challengeApdu(byte[] nonce) {
        byte[] apdu = new byte[5 + nonce.length + 1];
        apdu[0] = (byte) 0x80;
        apdu[1] = 0x10;
        apdu[2] = 0x00;
        apdu[3] = 0x00;
        apdu[4] = (byte) nonce.length;
        System.arraycopy(nonce, 0, apdu, 5, nonce.length);
        apdu[apdu.length - 1] = 0x00;
        return apdu;
    }

    static boolean isSwOk(byte[] resp) {
        return resp != null
                && resp.length >= 2
                && resp[resp.length - 2] == (byte) 0x90
                && resp[resp.length - 1] == 0x00;
    }

    static byte[] withStatus(byte[] data) {
        byte[] out = new byte[data.length + 2];
        System.arraycopy(data, 0, out, 0, data.length);
        out[data.length] = (byte) 0x90;
        out[data.length + 1] = 0x00;
        return out;
    }

    private static void putInt(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value >>> 24);
        dst[offset + 1] = (byte) (value >>> 16);
        dst[offset + 2] = (byte) (value >>> 8);
        dst[offset + 3] = (byte) value;
    }
}