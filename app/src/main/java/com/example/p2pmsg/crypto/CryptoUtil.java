package com.example.p2pmsg.crypto;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.NamedParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** E2E: X25519 -> SHA-256 (с привязкой к обоим публичным ключам) -> AES-256-GCM. Только JCA. */
public final class CryptoUtil {
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_BYTES = 12;
    private static final SecureRandom RNG = new SecureRandom();

    private CryptoUtil() {}

    public static KeyPair generateIdentity() throws GeneralSecurityException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("X25519");
        kpg.initialize(NamedParameterSpec.X25519);
        return kpg.generateKeyPair();
    }

    public static String encodePublic(PublicKey k) {
        return Base64.getEncoder().encodeToString(k.getEncoded());
    }

    public static PublicKey decodePublic(String b64) throws GeneralSecurityException {
        return KeyFactory.getInstance("X25519")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64)));
    }

    /** Общий ключ сессии. Для обеих сторон результат одинаковый. */
    public static SecretKey deriveSessionKey(PrivateKey myPriv, String myPubB64, String theirPubB64)
            throws GeneralSecurityException {
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(myPriv);
        ka.doPhase(decodePublic(theirPubB64), true);
        byte[] shared = ka.generateSecret();
        boolean mineFirst = myPubB64.compareTo(theirPubB64) < 0;
        String lo = mineFirst ? myPubB64 : theirPubB64;
        String hi = mineFirst ? theirPubB64 : myPubB64;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(shared);
        md.update("ITP-v1".getBytes(StandardCharsets.UTF_8));
        md.update(lo.getBytes(StandardCharsets.UTF_8));
        md.update(hi.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(md.digest(), "AES");
    }

    /** Результат: IV || ciphertext || tag. */
    public static byte[] encrypt(SecretKey key, byte[] plain) throws GeneralSecurityException {
        byte[] iv = new byte[IV_BYTES];
        RNG.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = c.doFinal(plain);
        byte[] out = new byte[IV_BYTES + ct.length];
        System.arraycopy(iv, 0, out, 0, IV_BYTES);
        System.arraycopy(ct, 0, out, IV_BYTES, ct.length);
        return out;
    }

    public static byte[] decrypt(SecretKey key, byte[] in) throws GeneralSecurityException {
        if (in.length < IV_BYTES + GCM_TAG_BITS / 8) throw new GeneralSecurityException("short");
        byte[] iv = Arrays.copyOfRange(in, 0, IV_BYTES);
        byte[] ct = Arrays.copyOfRange(in, IV_BYTES, in.length);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return c.doFinal(ct);
    }

    /** Код безопасности: у обоих собеседников одинаковый, при подмене ключей будет разным. */
    public static String safetyCode(String pubA, String pubB) {
        try {
            boolean aFirst = pubA.compareTo(pubB) < 0;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((aFirst ? pubA : pubB).getBytes(StandardCharsets.UTF_8));
            md.update((aFirst ? pubB : pubA).getBytes(StandardCharsets.UTF_8));
            byte[] d = md.digest();
            return String.format("%02X%02X-%02X%02X", d[0], d[1], d[2], d[3]);
        } catch (GeneralSecurityException e) {
            return "----";
        }
    }
}
