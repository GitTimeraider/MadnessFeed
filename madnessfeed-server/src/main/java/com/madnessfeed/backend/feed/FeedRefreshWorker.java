package com.madnessfeed.backend.feed;

import com.codahale.metrics.Meter;
import com.codahale.metrics.MetricRegistry;
import com.madnessfeed.MadnessFeedConfiguration;
import com.madnessfeed.backend.HttpGetter.NotModifiedException;
import com.madnessfeed.backend.HttpGetter.TooManyRequestsException;
import com.madnessfeed.backend.feed.FeedFetcher.FeedFetcherResult;
import com.madnessfeed.backend.feed.parser.FeedParserResult.Entry;
import com.madnessfeed.backend.model.Feed;

import jakarta.inject.Singleton;

import lombok.extern.slf4j.Slf4j;

import org.apache.commons.lang3.Strings;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls {@link FeedFetcher} and updates the Feed object, but does not update the database, ({@link
 * FeedRefreshUpdater} does that)
 */
@Slf4j
@Singleton
public class FeedRefreshWorker {

    private final FeedRefreshIntervalCalculator refreshIntervalCalculator;
    private final FeedFetcher fetcher;
    private final MadnessFeedConfiguration config;
    private final Meter feedFetched;

    /**
     * Last time the full content of a feed was downloaded, by feed id. Kept in memory: after a
     * restart, the first refresh of each feed downloads its full content.
     */
    private final Map<Long, Instant> lastFullFetch = new ConcurrentHashMap<>();

    public FeedRefreshWorker(
            FeedRefreshIntervalCalculator refreshIntervalCalculator,
            FeedFetcher fetcher,
            MadnessFeedConfiguration config,
            MetricRegistry metrics) {
        this.refreshIntervalCalculator = refreshIntervalCalculator;
        this.fetcher = fetcher;
        this.config = config;
        this.feedFetched = metrics.meter(MetricRegistry.name(getClass(), "feedFetched"));
    }

    public FeedRefreshWorkerResult update(Feed feed) {
        boolean conditional = isConditionalRequestAllowed(feed);
        try {
            String url = Optional.ofNullable(feed.getUrlAfterRedirect()).orElse(feed.getUrl());
            FeedFetcherResult result =
                    fetcher.fetch(
                            url,
                            false,
                            conditional ? feed.getLastModifiedHeader() : null,
                            conditional ? feed.getEtagHeader() : null,
                            feed.getLastContentHash());
            // stops here if NotModifiedException or any other exception is thrown
            markFullFetch(feed);

            List<Entry> entries = result.feed().entries();

            int maxFeedCapacity = config.database().cleanup().maxFeedCapacity();
            if (maxFeedCapacity > 0) {
                entries = entries.stream().limit(maxFeedCapacity).toList();
            }

            Duration entriesMaxAge = config.database().cleanup().entriesMaxAge();
            if (!entriesMaxAge.isZero()) {
                Instant threshold = Instant.now().minus(entriesMaxAge);
                entries =
                        entries.stream()
                                .filter(entry -> entry.published().isAfter(threshold))
                                .toList();
            }

            String urlAfterRedirect = result.urlAfterRedirect();
            if (Strings.CS.equals(url, urlAfterRedirect)) {
                urlAfterRedirect = null;
            }

            feed.setUrlAfterRedirect(urlAfterRedirect);
            feed.setLink(result.feed().link());
            feed.setIconUrl(result.feed().iconUrl());
            feed.setLastModifiedHeader(result.lastModifiedHeader());
            feed.setEtagHeader(result.lastETagHeader());
            feed.setLastContentHash(result.contentHash());
            feed.setLastPublishedDate(result.feed().lastPublishedDate());
            feed.setAverageEntryInterval(result.feed().averageEntryInterval());
            feed.setLastEntryDate(result.feed().lastEntryDate());

            feed.setErrorCount(0);
            feed.setMessage(null);
            feed.setDisabledUntil(
                    refreshIntervalCalculator.onFetchSuccess(
                            result.feed().lastPublishedDate(),
                            result.feed().averageEntryInterval(),
                            result.validFor()));

            return new FeedRefreshWorkerResult(feed, entries);
        } catch (NotModifiedException e) {
            log.debug("Feed not modified : {} - {}", feed.getUrl(), e.getMessage());
            if (!conditional) {
                // the full content was downloaded, it is identical to the previous one
                markFullFetch(feed);
            }

            feed.setErrorCount(0);
            feed.setMessage(e.getMessage());
            feed.setDisabledUntil(
                    refreshIntervalCalculator.onFeedNotModified(
                            feed.getLastPublishedDate(), feed.getAverageEntryInterval()));

            if (e.getNewLastModifiedHeader() != null) {
                feed.setLastModifiedHeader(e.getNewLastModifiedHeader());
            }

            if (e.getNewEtagHeader() != null) {
                feed.setEtagHeader(e.getNewEtagHeader());
            }

            return new FeedRefreshWorkerResult(feed, Collections.emptyList());
        } catch (TooManyRequestsException e) {
            log.debug("Too many requests : {}", feed.getUrl());

            feed.setErrorCount(feed.getErrorCount() + 1);
            feed.setMessage("Server indicated that we are sending too many requests");
            feed.setDisabledUntil(
                    refreshIntervalCalculator.onTooManyRequests(
                            e.getRetryAfter(), feed.getErrorCount()));

            return new FeedRefreshWorkerResult(feed, Collections.emptyList());
        } catch (Exception e) {
            log.debug("unable to refresh feed {}", feed.getUrl(), e);

            feed.setErrorCount(feed.getErrorCount() + 1);
            feed.setMessage("Unable to refresh feed : " + e.getMessage());
            feed.setDisabledUntil(refreshIntervalCalculator.onFetchError(feed.getErrorCount()));

            return new FeedRefreshWorkerResult(feed, Collections.emptyList());
        } finally {
            feedFetched.mark();
        }
    }

    /**
     * Whether the request may include the If-Modified-Since and If-None-Match headers. Some servers
     * keep answering "304 Not Modified" after the feed has changed (stale Last-Modified or ETag,
     * misconfigured cache), which would hide new entries until the validators change. The full
     * content is downloaded at least once per maximum refresh interval so that this cannot delay
     * new entries longer than that interval.
     */
    private boolean isConditionalRequestAllowed(Feed feed) {
        if (feed.getId() == null) {
            return true;
        }

        Instant last = lastFullFetch.get(feed.getId());
        return last != null && last.plus(config.feedRefresh().maxInterval()).isAfter(Instant.now());
    }

    private void markFullFetch(Feed feed) {
        if (feed.getId() != null) {
            lastFullFetch.put(feed.getId(), Instant.now());
        }
    }

    public record FeedRefreshWorkerResult(Feed feed, List<Entry> entries) {}
}
