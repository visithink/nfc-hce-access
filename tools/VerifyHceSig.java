import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

/**
 * 在没有读头硬件时，用 PC 端 JDK 验证手机 HCE 自检签名。
 *
 * 用法：
 *   java VerifyHceSig <pubHex> <nonceHex> <keyIdHex> <counter> <sigDerHex>
 */
public class VerifyHceSig {
    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("usage: VerifyHceSig <pubHex> <nonceHex> <keyIdHex> <counter> <sigDerHex>");
            System.exit(2);
        }
        byte[] pub = hex(args[0]);
        byte[] nonce = hex(args[1]);
        byte[] keyId = hex(args[2]);
        int counter = Integer.parseInt(args[3]);
        byte[] sig = hex(args[4]);

        if (pub.length != 65 || pub[0] != 0x04) {
            throw new IllegalArgumentException("pubKey 必须是 65 字节未压缩点（04 开头），实际 " + pub.length);
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(pub);
        byte[] expectKeyId = Arrays.copyOfRange(digest, 0, 8);
        System.out.println("keyId matches pubKey: " + Arrays.equals(expectKeyId, keyId));

        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(pub, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(pub, 33, 65));
        PublicKey pk = KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(new ECPoint(x, y), ecSpec));

        byte[] ctr = new byte[] {
                (byte) (counter >>> 24), (byte) (counter >>> 16),
                (byte) (counter >>> 8), (byte) counter,
        };
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(pk);
        verifier.update("HCE-ACCESS-V1".getBytes(StandardCharsets.US_ASCII));
        verifier.update(nonce);
        verifier.update(keyId);
        verifier.update(ctr);
        System.out.println("signature valid: " + verifier.verify(sig));
    }

    private static byte[] hex(String s) {
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("hex 长度必须为偶数");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}