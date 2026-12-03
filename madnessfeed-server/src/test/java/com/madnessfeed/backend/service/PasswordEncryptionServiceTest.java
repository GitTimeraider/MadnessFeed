package com.madnessfeed.backend.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;

class PasswordEncryptionServiceTest {

    private final PasswordEncryptionService passwordEncryptionService =
            new PasswordEncryptionService();

    @Test
    void authenticate() {
        String password = "password";
        byte[] salt = "abcdefgh".getBytes();

        byte[] encryptedPassword = passwordEncryptionService.getEncryptedPassword(password, salt);

        // make sure the encrypted password is always the same for a fixed salt
        Assertions.assertEquals(64, encryptedPassword.length);
        Assertions.assertArrayEquals(
                encryptedPassword, passwordEncryptionService.getEncryptedPassword(password, salt));
        Assertions.assertFalse(passwordEncryptionService.needsUpgrade(encryptedPassword));
        Assertions.assertTrue(
                passwordEncryptionService.authenticate(password, encryptedPassword, salt));
        Assertions.assertFalse(
                passwordEncryptionService.authenticate("wrong", encryptedPassword, salt));
    }

    @Test
    void authenticatesPasswordsHashedWithTheOldSettings() {
        // PBKDF2-HMAC-SHA1, 20000 iterations: what existing databases contain
        byte[] salt = "abcdefgh".getBytes();
        byte[] legacy = HexFormat.of().parseHex("8b4660158141d9f4f7865718b9a2b940a3e3cea9");

        Assertions.assertTrue(passwordEncryptionService.needsUpgrade(legacy));
        Assertions.assertTrue(passwordEncryptionService.authenticate("password", legacy, salt));
        Assertions.assertFalse(passwordEncryptionService.authenticate("wrong", legacy, salt));
    }

    @Test
    void generatesRandomSalts() {
        byte[] salt = passwordEncryptionService.generateSalt();
        Assertions.assertEquals(16, salt.length);
        Assertions.assertFalse(
                java.util.Arrays.equals(salt, passwordEncryptionService.generateSalt()));
    }
}
