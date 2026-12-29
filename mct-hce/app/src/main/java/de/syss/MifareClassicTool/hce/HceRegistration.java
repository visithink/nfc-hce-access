package de.syss.MifareClassicTool.hce;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 生成可直接写入 HCE 读头的单用户表登记包（JSON），格式见 docs/protocol.md 第 4 节。
 */
final class HceRegistration {
    private HceRegistration() {
    }

    static String buildPackage(String name, String cardNo, String keyIdHex,
                               String pubKeyHex, String updatedAtIso,
                               String validUntil) throws JSONException {
        JSONObject user = new JSONObject();
        user.put("keyId", keyIdHex);
        user.put("name", name == null ? "" : name);
        user.put("cardNo", cardNo);
        user.put("pubKey", pubKeyHex);
        user.put("validUntil", validUntil);
        user.put("status", "active");

        JSONArray users = new JSONArray();
        users.put(user);

        JSONObject table = new JSONObject();
        table.put("version", 1);
        table.put("updatedAt", updatedAtIso);
        table.put("users", users);
        table.put("revokedKeyIds", new JSONArray());
        return table.toString(2);
    }

    static String nowIso8601() {
        Date now = new Date();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        String base = fmt.format(now);
        int offsetMin = TimeZone.getDefault().getOffset(now.getTime()) / 60000;
        char sign = offsetMin >= 0 ? '+' : '-';
        int abs = Math.abs(offsetMin);
        return base + String.format(Locale.US, "%c%02d:%02d", sign, abs / 60, abs % 60);
    }

    static String defaultValidUntil() {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.YEAR, 1);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.getTime());
    }
}