package com.madnessfeed.security.network;

import com.madnessfeed.MadnessFeedConfiguration;

import io.vertx.core.http.HttpServerRequest;

import jakarta.inject.Singleton;

import lombok.extern.slf4j.Slf4j;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Restricts the application to clients from the networks configured in
 * madnessfeed.allowed-networks. Clients from other networks can only use the public pages.
 */
@Slf4j
@Singleton
public class NetworkAccessService {

    private static final List<IpNetwork> LOOPBACK =
            List.of(IpNetwork.parse("127.0.0.0/8"), IpNetwork.parse("::1/128"));

    private static final String X_FORWARDED_FOR = "X-Forwarded-For";
    private static final String FORWARDED = "Forwarded";
    private static final Pattern FORWARDED_FOR =
            Pattern.compile("(?i)(?:^|[;,])\\s*for\\s*=\\s*(\"[^\"]*\"|[^;,\\s]*)");
    private static final Pattern IPV4_WITH_PORT = Pattern.compile("^([0-9.]+):\\d+$");
    private static final Pattern IPV6_WITH_PORT = Pattern.compile("^\\[([0-9a-fA-F:.%]+)]:\\d+$");

    private final List<IpNetwork> allowedNetworks;
    private final boolean forwardedHeaderUsed;

    public NetworkAccessService(MadnessFeedConfiguration config) {
        this.allowedNetworks =
                config.allowedNetworks().orElse(List.of()).stream()
                        .filter(s -> !s.isBlank())
                        .map(IpNetwork::parse)
                        .toList();
        if (!allowedNetworks.isEmpty()) {
            log.info(
                    "access restricted to {} (and localhost), other networks can only open public pages",
                    allowedNetworks.stream().map(IpNetwork::definition).toList());
            warnIfForwardedHeadersAreTrustedFromAnywhere();
        }

        Config quarkusConfig = ConfigProvider.getConfig();
        this.forwardedHeaderUsed =
                quarkusConfig
                                .getOptionalValue(
                                        "quarkus.http.proxy.proxy-address-forwarding",
                                        Boolean.class)
                                .orElse(false)
                        && quarkusConfig
                                .getOptionalValue(
                                        "quarkus.http.proxy.allow-forwarded", Boolean.class)
                                .orElse(false);
    }

    /**
     * @return true if the client that sent this request may only access the public pages
     *     <p>The address of the client (as seen by the server, i.e. the forwarded address when a
     *     trusted reverse proxy is configured) must be in an allowed network, and so must every
     *     address listed in the forwarding headers. Reverse proxies usually append the address of
     *     the client to the X-Forwarded-For header they receive instead of replacing it, and the
     *     server uses the first address of that header: without this, a client could pretend to be
     *     on an allowed network by sending its own X-Forwarded-For header. A client that really is
     *     on an allowed network never has an address outside of the allowed networks in that chain.
     */
    public boolean isRestricted(HttpServerRequest request) {
        if (!isEnabled()) {
            return false;
        }

        String clientAddress =
                request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        if (isRestricted(clientAddress)) {
            return true;
        }

        for (String address : forwardedAddresses(request)) {
            if (isRestricted(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true if the client with the given IP address may only access the public pages
     */
    public boolean isRestricted(String clientAddress) {
        if (!isEnabled()) {
            return false;
        }

        byte[] address = IpNetwork.parseAddress(clientAddress);
        if (address == null) {
            // unknown address (e.g. unix socket): be safe
            return true;
        }
        boolean allowed =
                LOOPBACK.stream().anyMatch(n -> n.contains(address))
                        || allowedNetworks.stream().anyMatch(n -> n.contains(address));
        return !allowed;
    }

    private List<String> forwardedAddresses(HttpServerRequest request) {
        List<String> addresses = new ArrayList<>();
        for (String header : request.headers().getAll(X_FORWARDED_FOR)) {
            for (String token : header.split(",")) {
                // a blank or invalid element is kept, and refused by isRestricted()
                addresses.add(stripPort(token.trim()));
            }
        }
        if (forwardedHeaderUsed) {
            for (String header : request.headers().getAll(FORWARDED)) {
                Matcher matcher = FORWARDED_FOR.matcher(header);
                while (matcher.find()) {
                    String value = matcher.group(1);
                    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                        value = value.substring(1, value.length() - 1);
                    }
                    addresses.add(stripPort(value.trim()));
                }
            }
        }
        return addresses;
    }

    private static String stripPort(String address) {
        Matcher ipv4 = IPV4_WITH_PORT.matcher(address);
        if (ipv4.matches()) {
            return ipv4.group(1);
        }
        Matcher ipv6 = IPV6_WITH_PORT.matcher(address);
        if (ipv6.matches()) {
            return ipv6.group(1);
        }
        return address;
    }

    public boolean isEnabled() {
        return !allowedNetworks.isEmpty();
    }

    private static void warnIfForwardedHeadersAreTrustedFromAnywhere() {
        Config quarkusConfig = ConfigProvider.getConfig();
        boolean forwarding =
                quarkusConfig
                        .getOptionalValue(
                                "quarkus.http.proxy.proxy-address-forwarding", Boolean.class)
                        .orElse(false);
        boolean trustedProxies =
                quarkusConfig
                        .getOptionalValue("quarkus.http.proxy.trusted-proxies", String.class)
                        .filter(v -> !v.isBlank())
                        .isPresent();
        if (forwarding && !trustedProxies) {
            log.warn(
                    "quarkus.http.proxy.proxy-address-forwarding is enabled but"
                            + " quarkus.http.proxy.trusted-proxies is not set: any client can fake its address"
                            + " with a forwarded header and bypass madnessfeed.allowed-networks. Set"
                            + " quarkus.http.proxy.trusted-proxies to the address of your reverse proxy.");
        }
    }
}
