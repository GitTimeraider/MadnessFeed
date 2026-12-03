package com.madnessfeed.backend.service;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.io.Resources;
import com.madnessfeed.backend.favicon.Favicon;
import com.madnessfeed.backend.favicon.FaviconFetcher;
import com.madnessfeed.backend.model.Feed;

import io.quarkus.arc.All;

import jakarta.inject.Singleton;
import jakarta.ws.rs.core.MediaType;

import lombok.extern.slf4j.Slf4j;

import org.apache.commons.lang3.ArrayUtils;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;

@Singleton
@Slf4j
public class FeedFaviconService {

    /**
     * Headers to send with every icon: the icons come from remote websites and are served from our
     * origin, they must never be interpreted as anything else than an image, nor run scripts.
     */
    public static final Map<String, String> SECURITY_HEADERS =
            Map.of(
                    "X-Content-Type-Options",
                    "nosniff",
                    "Content-Security-Policy",
                    "default-src 'none'; style-src 'unsafe-inline'; sandbox",
                    "Content-Disposition",
                    "inline; filename=\"favicon\"");

    // Only image types are served, with the content type sent by the remote server. Anything else
    // (html, xml, ...) could run scripts on our origin when the address of an icon is opened
    // directly. SVG images can contain scripts too: icons are always served with headers that
    // prevent them from running, see SECURITY_HEADERS.
    private static final Set<String> ICON_MIMETYPE_ALLOWLIST =
            Set.of(
                    "image/x-icon",
                    "image/vnd.microsoft.icon",
                    "image/ico",
                    "image/icon",
                    "image/png",
                    "image/apng",
                    "image/jpeg",
                    "image/jpg",
                    "image/pjpeg",
                    "image/gif",
                    "image/webp",
                    "image/avif",
                    "image/bmp",
                    "image/x-ms-bmp",
                    "image/svg+xml");

    private static final long MIN_ICON_LENGTH = 100;
    private static final long MAX_ICON_LENGTH = 100000;

    // fetching an icon can take several outgoing requests (and their timeouts), keep the result
    // so that pages showing many icons (e.g. public pages, often embedded in an iframe of another
    // website that waits for them before it's done loading) don't wait on remote websites
    private static final Duration CACHE_EXPIRATION = Duration.ofHours(12);
    private static final long CACHE_MAXIMUM_WEIGHT = 5 * 1024 * 1024;

    private final List<FaviconFetcher> faviconFetchers;
    private final Favicon defaultFavicon;
    private final Cache<CacheKey, Favicon> cache =
            CacheBuilder.newBuilder()
                    .expireAfterWrite(CACHE_EXPIRATION)
                    .maximumWeight(CACHE_MAXIMUM_WEIGHT)
                    .<CacheKey, Favicon>weigher((key, icon) -> icon.icon().length)
                    .build();

    public FeedFaviconService(@All List<FaviconFetcher> faviconFetchers) throws IOException {
        this.faviconFetchers = faviconFetchers;
        this.defaultFavicon =
                new Favicon(
                        Resources.toByteArray(
                                Objects.requireNonNull(
                                        getClass().getResource("/images/default_favicon.gif"))),
                        "image/gif");
    }

    public Favicon fetchFavicon(Feed feed) {
        // the key contains every url the fetchers use so that a change in the feed fetches the icon
        // again
        CacheKey key = new CacheKey(feed.getUrl(), feed.getLink(), feed.getIconUrl());
        try {
            // concurrent requests for the same icon wait for a single fetch
            return cache.get(key, () -> doFetchFavicon(feed));
        } catch (ExecutionException e) {
            log.debug("Failed to fetch favicon for feed {}", feed.getUrl(), e);
            return defaultFavicon;
        }
    }

    private Favicon doFetchFavicon(Feed feed) {
        for (FaviconFetcher faviconFetcher : faviconFetchers) {
            Favicon icon = faviconFetcher.fetch(feed);
            if (isFaviconValid(icon)) {
                // many websites serve their favicon.ico as a generic binary file
                return isGenericBinary(icon.mediaType())
                        ? new Favicon(icon.icon(), "image/x-icon")
                        : icon;
            }
        }
        return defaultFavicon;
    }

    private static boolean isFaviconValid(Favicon favicon) {
        if (favicon == null || ArrayUtils.isEmpty(favicon.icon())) {
            return false;
        }

        long length = favicon.icon().length;
        if (length < MIN_ICON_LENGTH) {
            log.debug("Length {} below MIN_ICON_LENGTH {}", length, MIN_ICON_LENGTH);
            return false;
        }

        if (length > MAX_ICON_LENGTH) {
            log.debug("Length {} greater than MAX_ICON_LENGTH {}", length, MAX_ICON_LENGTH);
            return false;
        }

        MediaType mediaType = favicon.mediaType();
        String type =
                mediaType == null
                        ? null
                        : (mediaType.getType() + "/" + mediaType.getSubtype())
                                .toLowerCase(Locale.ROOT);
        if (type == null
                || !ICON_MIMETYPE_ALLOWLIST.contains(type) && !isGenericBinary(mediaType)) {
            log.debug("Content-Type {} is not an allowed image type", mediaType);
            return false;
        }

        return true;
    }

    private static boolean isGenericBinary(MediaType mediaType) {
        return mediaType != null
                && "octet-stream".equalsIgnoreCase(mediaType.getSubtype())
                && ("application".equalsIgnoreCase(mediaType.getType())
                        || "binary".equalsIgnoreCase(mediaType.getType()));
    }

    private record CacheKey(String url, String link, String iconUrl) {}
}
