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

/** E2E: X25519 -> SHA-256 -> AES-256-GCM. Только JCA, без сторонних библиотек. */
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

    public static SecretKey deriveSessionKey(PrivateKey mine, PublicKey theirs)
            throws GeneralSecurityException {
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(mine);
        ka.doPhase(theirs, true);
        byte[] shared = ka.generateSecret();
        byte[] key = MessageDigest.getInstance("SHA-256").digest(shared);
        return new SecretKeySpec(key, "AES");
    }

    /** Результат: Base64(IV || ciphertext || tag). */
    public static String encrypt(SecretKey key, String plaintext) throws GeneralSecurityException {
        byte[] iv = new byte[IV_BYTES];
        RNG.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[IV_BYTES + ct.length];
        System.arraycopy(iv, 0, out, 0, IV_BYTES);
        System.arraycopy(ct, 0, out, IV_BYTES, ct.length);
        return Base64.getEncoder().encodeToString(out);
    }

    public static String decrypt(SecretKey key, String payloadB64) throws GeneralSecurityException {
        byte[] in = Base64.getDecoder().decode(payloadB64);
        byte[] iv = Arrays.copyOfRange(in, 0, IV_BYTES);
        byte[] ct = Arrays.copyOfRange(in, IV_BYTES, in.length);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(c.doFinal(ct), StandardCharsets.UTF_8);
    }
}
