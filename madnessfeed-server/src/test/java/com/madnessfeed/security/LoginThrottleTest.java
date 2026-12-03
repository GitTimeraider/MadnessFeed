package com.madnessfeed.security;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class LoginThrottleTest {

    @Test
    void blocksAfterTooManyFailures() {
        LoginThrottle throttle = new LoginThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILED_ATTEMPTS; i++) {
            Assertions.assertFalse(throttle.isBlocked("Admin", "203.0.113.5"));
            throttle.recordFailure("Admin", "203.0.113.5");
        }

        Assertions.assertTrue(throttle.isBlocked("admin", "203.0.113.5"));
        // other clients and other accounts are not affected
        Assertions.assertFalse(throttle.isBlocked("admin", "203.0.113.6"));
        Assertions.assertFalse(throttle.isBlocked("someone", "203.0.113.5"));
    }

    @Test
    void successResetsTheCount() {
        LoginThrottle throttle = new LoginThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILED_ATTEMPTS - 1; i++) {
            throttle.recordFailure("admin", "203.0.113.5");
        }
        throttle.recordSuccess("admin", "203.0.113.5");
        throttle.recordFailure("admin", "203.0.113.5");

        Assertions.assertFalse(throttle.isBlocked("admin", "203.0.113.5"));
    }

    @Test
    void ipv6ClientsAreCountedByNetwork() {
        LoginThrottle throttle = new LoginThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILED_ATTEMPTS; i++) {
            throttle.recordFailure("admin", "2001:db8:1:2::" + (i + 1));
        }

        Assertions.assertTrue(throttle.isBlocked("admin", "2001:db8:1:2::ffff"));
        Assertions.assertFalse(throttle.isBlocked("admin", "2001:db8:1:3::1"));
    }
}
