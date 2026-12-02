package com.madnessfeed.backend;

import com.codahale.metrics.MetricRegistry;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.collect.Iterables;
import com.google.common.io.ByteStreams;
import com.google.common.net.HttpHeaders;
import com.madnessfeed.MadnessFeedConfiguration;
import com.madnessfeed.MadnessFeedConfiguration.HttpClientCache;

import jakarta.inject.Singleton;
import jakarta.ws.rs.core.CacheControl;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Lombok;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.protocol.RedirectLocations;
import org.apache.hc.client5.http.utils.DateUtils;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.util.Timeout;
import org.jboss.resteasy.reactive.common.headers.CacheControlDelegate;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Smart HTTP getter: handles gzip, ssl, last modified and etag headers */
@Singleton
@Slf4j
public class HttpGetter {
    private final MadnessFeedConfiguration config;
    private final InstantSource instantSource;
    private final CloseableHttpClient client;
    private final Cache<HttpRequest, HttpResponse> cache;

    /** Aborts requests that exceed {@code requestTimeout} */
    private final ScheduledExecutorService requestTimeoutScheduler =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("http-request-timeout").daemon().factory());

    public HttpGetter(
            MadnessFeedConfiguration config,
            InstantSource instantSource,
            HttpClientFactory httpClientFactory,
            MetricRegistry metrics) {
        this.config = config;
        this.instantSource = instantSource;
        this.client = httpClientFactory.newClient(config.feedRefresh().httpThreads());
        this.cache = newCache(config);

        metrics.registerGauge(
                MetricRegistry.name(getClass(), "cache", "size"),
                () -> cache == null ? 0 : cache.size());
        metrics.registerGauge(
                MetricRegistry.name(getClass(), "cache", "memoryUsage"),
                () ->
                        cache == null
                                ? 0
                                : cache.asMap().values().stream()
                                        .mapToInt(e -> ArrayUtils.getLength(e.content))
                                        .sum());
    }

    public HttpResult get(String url)
            throws IOException,
                    NotModifiedException,
                    TooManyRequestsException,
                    SchemeNotAllowedException {
        return get(HttpRequest.builder(url).build());
    }

    public HttpResult get(HttpRequest request)
            throws IOException,
                    NotModifiedException,
                    TooManyRequestsException,
                    SchemeNotAllowedException {
        URI uri = URI.create(request.getUrl());
        ensureHttpScheme(uri.getScheme());

        final HttpResponse response;
        if (cache == null) {
            response = invoke(request);
        } else {
            try {
                response = cache.get(request, () -> invoke(request));
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException ioe) {
                    throw ioe;
                } else {
                    throw Lombok.sneakyThrow(e);
                }
            }
        }

        int code = response.code();
        if (code == HttpStatus.SC_TOO_MANY_REQUESTS
                || code == HttpStatus.SC_SERVICE_UNAVAILABLE && response.retryAfter() != null) {
            throw new TooManyRequestsException(response.retryAfter());
        }

        if (code == HttpStatus.SC_NOT_MODIFIED) {
            throw new NotModifiedException("'304 - not modified' http code received");
        }

        if (code >= 300) {
            throw new HttpResponseException(code, "Server returned HTTP error code " + code);
        }

        String lastModifiedHeader = response.lastModifiedHeader();
        String eTagHeader = response.eTagHeader();

        Duration validFor =
                Optional.ofNullable(response.cacheControl())
                        .filter(cc -> cc.getMaxAge() >= 0)
                        .map(cc -> Duration.ofSeconds(cc.getMaxAge()))
                        .orElse(Duration.ZERO);

        return new HttpResult(
                response.content(),
                response.contentType(),
                lastModifiedHeader,
                eTagHeader,
                response.urlAfterRedirect(),
                validFor);
    }

    private void ensureHttpScheme(String scheme) throws SchemeNotAllowedException {
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new SchemeNotAllowedException(scheme);
        }
    }

    private HttpResponse invoke(HttpRequest request) throws IOException {
        log.debug("fetching {}", request.getUrl());

        HttpClientContext context = HttpClientContext.create();
        context.setRequestConfig(
                RequestConfig.custom()
                        .setResponseTimeout(Timeout.of(config.httpClient().responseTimeout()))
                        // causes issues with some feeds
                        // see https://issues.apache.org/jira/browse/HTTPCLIENT-2344
                        .setProtocolUpgradeEnabled(false)
                        .build());

        // abort the request (and close its connection) if it takes too long as a whole. The
        // socket and response timeouts only apply between two packets, a server sending data
        // slowly or endlessly would otherwise hold one of the few http threads forever
        HttpGet httpGet = request.toClassicHttpRequest();
        Duration requestTimeout = config.httpClient().requestTimeout();
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> timeout =
                requestTimeoutScheduler.schedule(
                        () -> {
                            timedOut.set(true);
                            httpGet.cancel();
                        },
                        requestTimeout.toMillis(),
                        TimeUnit.MILLISECONDS);
        try {
            return execute(request, httpGet, context);
        } catch (IOException e) {
            if (timedOut.get()) {
                throw new IOException(
                        "Request aborted after exceeding the request timeout of " + requestTimeout,
                        e);
            }
            throw e;
        } finally {
            timeout.cancel(false);
        }
    }

    private HttpResponse execute(HttpRequest request, HttpGet httpGet, HttpClientContext context)
            throws IOException {
        return client.execute(
                httpGet,
                context,
                resp -> {
                    byte[] content =
                            resp.getEntity() == null
                                    ? null
                                    : toByteArray(
                                            httpGet,
                                            resp.getEntity(),
                                            config.httpClient().maxResponseSize().asLongValue());
                    int code = resp.getCode();
                    String lastModifiedHeader =
                            Optional.ofNullable(resp.getFirstHeader(HttpHeaders.LAST_MODIFIED))
                                    .map(NameValuePair::getValue)
                                    .map(StringUtils::trimToNull)
                                    .orElse(null);
                    String eTagHeader =
                            Optional.ofNullable(resp.getFirstHeader(HttpHeaders.ETAG))
                                    .map(NameValuePair::getValue)
                                    .map(StringUtils::trimToNull)
                                    .orElse(null);

                    CacheControl cacheControl =
                            Optional.ofNullable(resp.getFirstHeader(HttpHeaders.CACHE_CONTROL))
                                    .map(NameValuePair::getValue)
                                    .map(StringUtils::trimToNull)
                                    .map(HttpGetter::toCacheControl)
                                    .orElse(null);

                    Instant retryAfter =
                            Optional.ofNullable(resp.getFirstHeader(HttpHeaders.RETRY_AFTER))
                                    .map(NameValuePair::getValue)
                                    .map(StringUtils::trimToNull)
                                    .map(this::toInstant)
                                    .orElse(null);

                    String contentType =
                            Optional.ofNullable(resp.getEntity())
                                    .map(HttpEntity::getContentType)
                                    .orElse(null);
                    String urlAfterRedirect =
                            Optional.ofNullable(context.getRedirectLocations())
                                    .map(RedirectLocations::getAll)
                                    .map(l -> Iterables.getLast(l, null))
                                    .map(URI::toString)
                                    .orElse(request.getUrl());

                    return new HttpResponse(
                            code,
                            lastModifiedHeader,
                            eTagHeader,
                            cacheControl,
                            retryAfter,
                            content,
                            contentType,
                            urlAfterRedirect);
                });
    }

    private static CacheControl toCacheControl(String headerValue) {
        try {
            return CacheControlDelegate.INSTANCE.fromString(headerValue);
        } catch (Exception e) {
            log.debug("Invalid Cache-Control header: {}", headerValue);
            return null;
        }
    }

    private Instant toInstant(String headerValue) {
        if (headerValue == null) {
            return null;
        }

        if (StringUtils.isNumeric(headerValue)) {
            return instantSource.instant().plusSeconds(Long.parseLong(headerValue));
        }

        return DateUtils.parseStandardDate(headerValue);
    }

    /**
     * Reads the response, aborting the request if it is larger than maxBytes. Closing the stream of
     * a response that was not fully read makes the http client read the rest of it to reuse the
     * connection, which never ends if the server sends data endlessly.
     */
    private static byte[] toByteArray(HttpGet httpGet, HttpEntity entity, long maxBytes)
            throws IOException {
        if (entity.getContentLength() > maxBytes) {
            httpGet.cancel();
            throw new IOException(
                    "Response size (%s bytes) exceeds the maximum allowed size (%s bytes)"
                            .formatted(entity.getContentLength(), maxBytes));
        }

        try (InputStream input = entity.getContent()) {
            if (input == null) {
                return null;
            }

            byte[] bytes = ByteStreams.limit(input, maxBytes + 1).readAllBytes();
            if (bytes.length > maxBytes) {
                httpGet.cancel();
                throw new IOException(
                        "Response size exceeds the maximum allowed size (%s bytes)"
                                .formatted(maxBytes));
            }
            return bytes;
        }
    }

    private static Cache<HttpRequest, HttpResponse> newCache(MadnessFeedConfiguration config) {
        HttpClientCache cacheConfig = config.httpClient().cache();
        if (!cacheConfig.enabled()) {
            return null;
        }

        return CacheBuilder.newBuilder()
                .weigher((HttpRequest key, HttpResponse value) ->
                        value.content() != null ? value.content().length : 0)
                .maximumWeight(cacheConfig.maximumMemorySize().asLongValue())
                .expireAfterWrite(cacheConfig.expiration())
                .build();
    }

    public static class SchemeNotAllowedException extends Exception {
        private static final long serialVersionUID = 1L;

        public SchemeNotAllowedException(String scheme) {
            super("Scheme not allowed: " + scheme);
        }
    }

    @Getter
    public static class NotModifiedException extends Exception {
        private static final long serialVersionUID = 1L;

        /** if the value of this header changed, this is its new value */
        private final String newLastModifiedHeader;

        /** if the value of this header changed, this is its new value */
        private final String newEtagHeader;

        public NotModifiedException(String message) {
            this(message, null, null);
        }

        public NotModifiedException(
                String message, String newLastModifiedHeader, String newEtagHeader) {
            super(message);
            this.newLastModifiedHeader = newLastModifiedHeader;
            this.newEtagHeader = newEtagHeader;
        }
    }

    @RequiredArgsConstructor
    @Getter
    public static class TooManyRequestsException extends Exception {
        private static final long serialVersionUID = 1L;

        private final Instant retryAfter;
    }

    @Getter
    public static class HttpResponseException extends IOException {
        private static final long serialVersionUID = 1L;

        private final int code;

        public HttpResponseException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    @Builder(builderMethodName = "")
    @EqualsAndHashCode
    @Getter
    public static class HttpRequest {
        private String url;
        private String lastModified;
        private String eTag;

        public static HttpRequestBuilder builder(String url) {
            return new HttpRequestBuilder().url(url);
        }

        public HttpGet toClassicHttpRequest() {
            HttpGet req = new HttpGet(url);
            if (lastModified != null) {
                req.addHeader(HttpHeaders.IF_MODIFIED_SINCE, lastModified);
            }
            if (eTag != null) {
                req.addHeader(HttpHeaders.IF_NONE_MATCH, eTag);
            }
            return req;
        }
    }

    private record HttpResponse(
            int code,
            String lastModifiedHeader,
            String eTagHeader,
            CacheControl cacheControl,
            Instant retryAfter,
            byte[] content,
            String contentType,
            String urlAfterRedirect) {}

    public record HttpResult(
            byte[] content,
            String contentType,
            String lastModifiedSince,
            String eTag,
            String urlAfterRedirect,
            Duration validFor) {}
}
