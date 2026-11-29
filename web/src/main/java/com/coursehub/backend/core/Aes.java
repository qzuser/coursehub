package com.coursehub.backend.core;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** 智慧树 AES-128-CBC 加密（对应 Python zhs/crypto.py Cipher）。 */
public final class Aes {
    private final byte[] key;
    private final byte[] iv;

    public Aes(String key, String iv) {
        this.key = key.getBytes(StandardCharsets.UTF_8);
        this.iv = iv.getBytes(StandardCharsets.UTF_8);
    }

    /** 与 Python Cipher.encrypt 等价：PKCS7(UTF-8) → AES-CBC → base64。 */
    public String encrypt(String plaintext) {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(iv));
            byte[] enc = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(enc);
        } catch (Exception e) {
            throw new RuntimeException("AES 加密失败", e);
        }
    }
}
