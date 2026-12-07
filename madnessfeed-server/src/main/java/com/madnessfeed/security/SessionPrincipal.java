package com.madnessfeed.security;

import com.madnessfeed.backend.model.User;

import lombok.experimental.UtilityClass;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Name of the principal of an authenticated user: the id of the user, followed by a stamp derived
 * from the password of the user.
 *
 * <p>The name is what is stored in the (encrypted) login cookie. Because the stamp changes when the
 * password changes, the login cookies issued before a password change stop being accepted.
 */
@UtilityClass
public class SessionPrincipal {

    private static final char SEPARATOR = ':';

    public static String of(User user) {
        return user.getId() + String.valueOf(SEPARATOR) + stamp(user);
    }

    /**
     * @return the id of the user, or null if the name of the principal is invalid
     */
    public static Long userId(String principalName) {
        if (principalName == null) {
            return null;
        }
        int separator = principalName.indexOf(SEPARATOR);
        String id = separator < 0 ? principalName : principalName.substring(0, separator);
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * @return true if the name of the principal was built for this user and its current password
     */
    public static boolean matches(String principalName, User user) {
        if (principalName == null || user == null) {
            return false;
        }
        return MessageDigest.isEqual(
                principalName.getBytes(StandardCharsets.UTF_8),
                of(user).getBytes(StandardCharsets.UTF_8));
    }

    private static String stamp(User user) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("madnessfeed-session".getBytes(StandardCharsets.UTF_8));
            if (user.getPassword() != null) {
                digest.update(user.getPassword());
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
