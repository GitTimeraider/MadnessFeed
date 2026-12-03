package com.madnessfeed.security;

import com.madnessfeed.backend.model.User;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class SessionPrincipalTest {

    @Test
    void sessionsAreBoundToThePassword() {
        User user = new User();
        user.setId(42L);
        user.setPassword(new byte[] {1, 2, 3});

        String principal = SessionPrincipal.of(user);
        Assertions.assertEquals(42L, SessionPrincipal.userId(principal));
        Assertions.assertTrue(SessionPrincipal.matches(principal, user));

        user.setPassword(new byte[] {4, 5, 6});
        Assertions.assertFalse(SessionPrincipal.matches(principal, user));
    }

    @Test
    void sessionsOfAnotherUserOrWithoutStampAreRefused() {
        User user = new User();
        user.setId(42L);
        user.setPassword(new byte[] {1, 2, 3});
        User other = new User();
        other.setId(43L);
        other.setPassword(new byte[] {1, 2, 3});

        Assertions.assertFalse(SessionPrincipal.matches(SessionPrincipal.of(other), user));
        Assertions.assertFalse(SessionPrincipal.matches("42", user));
        Assertions.assertFalse(SessionPrincipal.matches(null, user));
        Assertions.assertEquals(42L, SessionPrincipal.userId("42"));
        Assertions.assertNull(SessionPrincipal.userId("abc:def"));
    }
}
