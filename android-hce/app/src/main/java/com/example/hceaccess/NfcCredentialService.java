package com.example.hceaccess;

import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.util.Log;

/**
 * HCE 门禁凭证服务：只做系统回调转发，协议实现在 HceProtocol。
 *
 * 清单里 android:requireDeviceUnlock="true" 已让系统在锁屏时不唤起本服务，
 * HceProtocol 内再检查一次 KeyguardManager，作为双保险。
 */
public class NfcCredentialService extends HostApduService {
    private static final String TAG = "NfcCredentialService";

    public static final byte PROTOCOL_VERSION = HceProtocol.PROTOCOL_VERSION;
    public static final byte[] AID = HceProtocol.AID;

    @Override
    public byte[] processCommandApdu(byte[] apdu, Bundle extras) {
        return HceProtocol.process(this, apdu);
    }

    @Override
    public void onDeactivated(int reason) {
        Log.d(TAG, "onDeactivated reason=" + reason);
    }
}