package de.syss.MifareClassicTool.hce;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 只读 NDEF Type 4 Tag（NFC Forum）模拟，与门禁自定义 AID 共存。
 *
 * 支持的 AID：D2760000850101（NDEF Tag Application）
 * 文件：CC=E103，NDEF=E104；只读，写入请求返回 6982。
 * 读取内容为当前激活卡片的文本 NDEF 记录（卡号 / keyId / 名称），不含私钥或签名。
 */
final class NdefEmulator {
    static final byte[] NDEF_AID = new byte[] {
            (byte) 0xD2, 0x76, 0x00, 0x00, (byte) 0x85, 0x01, 0x01,
    };
    static final String NDEF_AID_HEX = "D2760000850101";

    private static final int FILE_NONE = 0;
    private static final int FILE_CC = 1;
    private static final int FILE_NDEF = 2;

    private static final int MAX_NDEF_FILE_SIZE = 0x00FF;
    private static final byte[] CC = new byte[] {
            0x00, 0x0F, 0x20, 0x00, 0x3B, 0x00, 0x34,
            0x04, 0x06, (byte) 0xE1, 0x04, 0x00, (byte) 0xFF, 0x00, (byte) 0xFF,
    };

    private static final byte[] SW_OK = new byte[] { (byte) 0x90, 0x00 };
    private static final byte[] SW_WRONG_LENGTH = new byte[] { 0x67, 0x00 };
    private static final byte[] SW_SECURITY = new byte[] { 0x69, (byte) 0x82 };
    private static final byte[] SW_NOT_FOUND = new byte[] { 0x6A, (byte) 0x82 };
    private static final byte[] SW_UNSUPPORTED = new byte[] { 0x6D, 0x00 };

    private boolean appSelected;
    private int selectedFile = FILE_NONE;

    synchronized void reset() {
        appSelected = false;
        selectedFile = FILE_NONE;
    }

    /**
     * 返回 null 表示该 APDU 不属于 NDEF 会话（交给 HceProtocol 处理），
     * 非 null 表示已处理并返回完整 R-APDU（含 SW1SW2）。
     */
    synchronized byte[] process(Context context, byte[] apdu) {
        if (apdu == null || apdu.length < 4) return null;
        int cla = apdu[0] & 0xFF;
        int ins = apdu[1] & 0xFF;
        int p1 = apdu[2] & 0xFF;
        int p2 = apdu[3] & 0xFF;

        if (cla == 0x00 && ins == 0xA4 && p1 == 0x04) {
            if (isSelectAid(apdu)) {
                appSelected = true;
                selectedFile = FILE_NONE;
                HceDebugLog.i(context, "NDEF_SELECT", "ok aid=" + NDEF_AID_HEX
                        + " activeCard=" + activeCardDesc(context));
                return SW_OK;
            }
            // 选择其他 AID：退出 NDEF 会话，交给 HceProtocol 处理自定义门禁 AID。
            appSelected = false;
            selectedFile = FILE_NONE;
            return null;
        }

        if (!appSelected) return null;

        if (cla == 0x00 && ins == 0xA4 && p1 == 0x00) {
            if (apdu.length < 7) return SW_WRONG_LENGTH;
            int lc = apdu[4] & 0xFF;
            if (lc != 2 || apdu.length < 7) return SW_WRONG_LENGTH;
            int fid = ((apdu[5] & 0xFF) << 8) | (apdu[6] & 0xFF);
            if (fid == 0xE103) {
                selectedFile = FILE_CC;
                return SW_OK;
            }
            if (fid == 0xE104) {
                selectedFile = FILE_NDEF;
                return SW_OK;
            }
            HceDebugLog.w(context, "NDEF_SELECT_FILE", String.format("unknown file=%04X", fid));
            return SW_NOT_FOUND;
        }

        if (cla == 0x00 && ins == 0xB0) {
            if (selectedFile == FILE_NONE) return SW_SECURITY;
            int offset = ((p1 & 0xFF) << 8) | (p2 & 0xFF);
            int le = apdu.length >= 5 ? (apdu[4] & 0xFF) : 0;
            if (le == 0) le = 256;
            byte[] file = selectedFile == FILE_CC ? CC : buildNdefFile(context);
            if (offset >= file.length) {
                HceDebugLog.w(context, "NDEF_READ",
                        "offset beyond EOF offset=" + offset + " len=" + file.length);
                return new byte[] { 0x6B, 0x00 };
            }
            int n = Math.min(le, file.length - offset);
            if (n > 256) n = 256;
            byte[] resp = new byte[n + 2];
            System.arraycopy(file, offset, resp, 0, n);
            resp[n] = (byte) 0x90;
            resp[n + 1] = 0x00;
            HceDebugLog.i(context, "NDEF_READ",
                    "file=" + (selectedFile == FILE_CC ? "CC" : "NDEF")
                            + " offset=" + offset + " len=" + n);
            return resp;
        }

        if (cla == 0x00 && ins == 0xD6) {
            HceDebugLog.w(context, "NDEF_WRITE", "rejected: NDEF is read-only");
            return SW_SECURITY;
        }

        HceDebugLog.w(context, "NDEF_UNSUPPORTED",
                String.format("cla=%02X ins=%02X p1=%02X p2=%02X apdu=%s",
                        cla, ins, p1, p2, HceProtocol.hex(apdu)));
        return SW_UNSUPPORTED;
    }

    static boolean isSelectAid(byte[] apdu) {
        if (apdu == null || apdu.length < 5) return false;
        int lc = apdu[4] & 0xFF;
        if (lc != NDEF_AID.length || apdu.length < 5 + lc) return false;
        for (int i = 0; i < NDEF_AID.length; i++) {
            if (apdu[5 + i] != NDEF_AID[i]) return false;
        }
        return true;
    }

    static byte[] selectAidApdu() {
        byte[] apdu = new byte[5 + NDEF_AID.length + 1];
        apdu[0] = 0x00;
        apdu[1] = (byte) 0xA4;
        apdu[2] = 0x04;
        apdu[3] = 0x00;
        apdu[4] = (byte) NDEF_AID.length;
        System.arraycopy(NDEF_AID, 0, apdu, 5, NDEF_AID.length);
        apdu[apdu.length - 1] = 0x00;
        return apdu;
    }

    static byte[] readBinaryApdu(int offset, int le) {
        return new byte[] {
                0x00, (byte) 0xB0, (byte) ((offset >>> 8) & 0xFF), (byte) (offset & 0xFF),
                (byte) (le & 0xFF),
        };
    }

    /** 2 字节 NLEN + NDEF Message。 */
    static byte[] buildNdefFile(Context context) {
        byte[] message = buildNdefMessage(context);
        byte[] file = new byte[2 + message.length];
        file[0] = (byte) ((message.length >>> 8) & 0xFF);
        file[1] = (byte) (message.length & 0xFF);
        System.arraycopy(message, 0, file, 2, message.length);
        return file;
    }

    /** 单条 Text RTD 记录（UTF-8，语言码 zh）；超长时截断文本保证不超过 NDEF 文件上限。 */
    static byte[] buildNdefMessage(Context context) {
        CredentialStore.Card card = null;
        String keyId = "--------";
        try {
            card = CredentialStore.getActiveCard(context);
            if (card != null) {
                keyId = CredentialStore.keyIdHex(context, card);
            }
        } catch (Throwable ignored) {
            // 卡片不可用时仍展示占位 NDEF，不影响自定义 AID 协议。
        }
        String cardNo = card != null ? card.cardNo : "--------";
        String name = card != null ? card.name : "";
        String text = "HCE 门禁卡\n卡号 " + cardNo + "\nkeyId " + keyId
                + (name.isEmpty() ? "" : "\n名称 " + name);

        byte[] lang = "zh".getBytes(StandardCharsets.US_ASCII);
        // Text record 头：D1 01 LEN 54，payload：status + lang + text；总长度不超过 MAX_NDEF_FILE_SIZE。
        int maxPayload = MAX_NDEF_FILE_SIZE - 2 - 4;
        byte[] textBytes;
        while (true) {
            textBytes = text.getBytes(StandardCharsets.UTF_8);
            int payloadLen = 1 + lang.length + textBytes.length;
            if (payloadLen <= maxPayload || text.isEmpty()) break;
            int cp = text.codePointBefore(text.length());
            text = text.substring(0, text.length() - Character.charCount(cp));
        }
        int payloadLen = 1 + lang.length + textBytes.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xD1); // MB=1, ME=1, SR=1, TNF=1 (well-known)
        out.write(0x01); // type length
        out.write(payloadLen & 0xFF);
        out.write('T');
        out.write(0x02); // UTF-8, language code length = 2
        out.write(lang, 0, lang.length);
        out.write(textBytes, 0, textBytes.length);
        return out.toByteArray();
    }

    private static String activeCardDesc(Context context) {
        try {
            CredentialStore.Card card = CredentialStore.getActiveCard(context);
            return card == null ? "none" : (card.name + "/" + card.cardNo);
        } catch (Throwable t) {
            return "?";
        }
    }
}