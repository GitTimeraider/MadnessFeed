package com.madnessfeed.security;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.madnessfeed.security.network.IpNetwork;

import jakarta.inject.Singleton;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Slows down password guessing: after too many failed logins for an account from the same address,
 * further attempts for that account from that address are refused for a while.
 *
 * <p>The count is kept per account and client address (not per account only), so that someone
 * guessing passwords can't lock the owner of the account out.
 */
@Slf4j
@Singleton
public class LoginThrottle {

    public static final int MAX_FAILED_ATTEMPTS = 10;
    public static final Duration WINDOW = Duration.ofMinutes(15);

    private final Cache<String, AtomicInteger> failedAttempts =
            CacheBuilder.newBuilder().expireAfterWrite(WINDOW).maximumSize(100_000).build();

    /**
     * @return true if logins for this account from this address are refused for now
     */
    public boolean isBlocked(String nameOrEmail, String clientAddress) {
        AtomicInteger failures = failedAttempts.getIfPresent(key(nameOrEmail, clientAddress));
        return failures != null && failures.get() >= MAX_FAILED_ATTEMPTS;
    }

    public void recordFailure(String nameOrEmail, String clientAddress) {
        try {
            int count =
                    failedAttempts
                            .get(key(nameOrEmail, clientAddress), AtomicInteger::new)
                            .incrementAndGet();
            if (count == MAX_FAILED_ATTEMPTS) {
                log.warn(
                        "{} failed login attempts from {}, further attempts for this account from"
                                + " this address are refused for {} minutes",
                        count,
                        clientAddress,
                        WINDOW.toMinutes());
            }
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    public void recordSuccess(String nameOrEmail, String clientAddress) {
        failedAttempts.invalidate(key(nameOrEmail, clientAddress));
    }

    /** forget all failed attempts */
    public void clear() {
        failedAttempts.invalidateAll();
    }

    private static String key(String nameOrEmail, String clientAddress) {
        String name = nameOrEmail == null ? "" : nameOrEmail.trim().toLowerCase(Locale.ROOT);
        return name + '|' + network(clientAddress);
    }

    /** IPv6 clients usually control a whole /64 network, count them as a single client */
    private static String network(String clientAddress) {
        byte[] address = IpNetwork.parseAddress(clientAddress);
        if (address == null) {
            return "unknown";
        }
        return HexFormat.of().formatHex(address, 0, Math.min(address.length, 8));
    }
}
