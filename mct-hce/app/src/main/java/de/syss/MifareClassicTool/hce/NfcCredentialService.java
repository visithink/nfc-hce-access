package de.syss.MifareClassicTool.hce;

import android.nfc.cardemulation.HostApduService;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

/**
 * HCE 门禁凭证服务：做系统回调转发并记录与读头的原始 APDU 收发；
 * 协议实现在 HceProtocol。清单里 apduservice_hce.xml 设置了 requireDeviceUnlock="true"。
 */
public class NfcCredentialService extends HostApduService {
    private static final String TAG = "NfcCredentialService";

    public static final byte PROTOCOL_VERSION = HceProtocol.PROTOCOL_VERSION;
    public static final byte[] AID = HceProtocol.AID;

    private final NdefEmulator ndefEmulator = new NdefEmulator();

    @Override
    public byte[] processCommandApdu(byte[] apdu, Bundle extras) {
        // HCE 凭证依赖 AndroidKeyStore EC 密钥（API 23+），旧系统上直接返回内部错误。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return new byte[] { 0x6F, 0x00 };
        }
        HceDebugLog.i(this, "READER_RX", HceProtocol.hex(apdu));
        // 先尝试 NDEF Type 4 Tag 会话；返回 null 时再走自定义门禁 AID 协议。
        byte[] resp = ndefEmulator.process(this, apdu);
        if (resp == null) {
            resp = HceProtocol.process(this, apdu);
        }
        HceDebugLog.i(this, "READER_TX", HceProtocol.hex(resp));
        return resp;
    }

    @Override
    public void onDeactivated(int reason) {
        ndefEmulator.reset();
        String meaning;
        switch (reason) {
            case DEACTIVATION_LINK_LOSS:
                meaning = "LINK_LOSS";
                break;
            case DEACTIVATION_DESELECTED:
                meaning = "DESELECTED";
                break;
            default:
                meaning = "OTHER";
                break;
        }
        Log.d(TAG, "onDeactivated reason=" + reason);
        HceDebugLog.i(this, "READER_OFF", "reason=" + reason + "(" + meaning + ")");
    }
}