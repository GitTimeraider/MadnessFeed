package com.madnessfeed.backend.service;

import jakarta.inject.Singleton;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.commons.lang3.StringUtils;

import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Hashes passwords with PBKDF2.
 *
 * <p>Passwords used to be hashed with PBKDF2-HMAC-SHA1 and 20,000 iterations, which is far below
 * what is recommended today. They are now hashed with PBKDF2-HMAC-SHA512 and 210,000 iterations.
 * The two formats are told apart by the length of the hash, and the hash of a user is upgraded the
 * next time the user logs in (see {@link #needsUpgrade(byte[])}).
 */
@Slf4j
@RequiredArgsConstructor
@Singleton
public class PasswordEncryptionService {

    private static final String LEGACY_ALGORITHM = "PBKDF2WithHmacSHA1";
    private static final int LEGACY_ITERATIONS = 20000;
    private static final int LEGACY_KEY_LENGTH_BITS = 160;

    private static final String ALGORITHM = "PBKDF2WithHmacSHA512";
    private static final int ITERATIONS = 210000;
    private static final int KEY_LENGTH_BITS = 512;

    private static final int SALT_LENGTH_BYTES = 16;

    public boolean authenticate(String attemptedPassword, byte[] encryptedPassword, byte[] salt) {
        if (StringUtils.isBlank(attemptedPassword) || encryptedPassword == null) {
            return false;
        }

        // hash the clear-text password the same way the stored password was hashed
        byte[] encryptedAttemptedPassword =
                needsUpgrade(encryptedPassword)
                        ? hash(
                                attemptedPassword,
                                salt,
                                LEGACY_ALGORITHM,
                                LEGACY_ITERATIONS,
                                LEGACY_KEY_LENGTH_BITS)
                        : getEncryptedPassword(attemptedPassword, salt);
        if (encryptedAttemptedPassword == null) {
            return false;
        }

        return MessageDigest.isEqual(encryptedPassword, encryptedAttemptedPassword);
    }

    /**
     * @return true if this password was hashed with the old, weaker settings and should be hashed
     *     again with {@link #getEncryptedPassword(String, byte[])} when the clear-text password is
     *     known (i.e. when the user logs in)
     */
    public boolean needsUpgrade(byte[] encryptedPassword) {
        return encryptedPassword != null && encryptedPassword.length == LEGACY_KEY_LENGTH_BITS / 8;
    }

    public byte[] getEncryptedPassword(String password, byte[] salt) {
        return hash(password, salt, ALGORITHM, ITERATIONS, KEY_LENGTH_BITS);
    }

    private static byte[] hash(
            String password, byte[] salt, String algorithm, int iterations, int keyLengthBits) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, keyLengthBits);
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance(algorithm);
            SecretKey key = f.generateSecret(spec);
            return key.getEncoded();
        } catch (Exception e) {
            // should never happen
            log.error(e.getMessage(), e);
            return null;
        } finally {
            spec.clearPassword();
        }
    }

    public byte[] generateSalt() {
        byte[] salt = new byte[SALT_LENGTH_BYTES];
        // not a static field: a SecureRandom must not be created at native image build time
        new SecureRandom().nextBytes(salt);
        return salt;
    }
}
