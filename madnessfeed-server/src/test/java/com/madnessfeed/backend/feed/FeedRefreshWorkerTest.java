package com.madnessfeed.backend.feed;

import com.codahale.metrics.MetricRegistry;
import com.madnessfeed.MadnessFeedConfiguration;
import com.madnessfeed.backend.HttpGetter.NotModifiedException;
import com.madnessfeed.backend.feed.FeedFetcher.FeedFetcherResult;
import com.madnessfeed.backend.feed.parser.FeedParserResult;
import com.madnessfeed.backend.model.Feed;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

class FeedRefreshWorkerTest {

    private static final String URL = "https://example.com/feed";
    private static final String LAST_MODIFIED = "Mon, 23 Nov 2026 10:00:00 GMT";
    private static final String ETAG = "\"abc\"";
    private static final String HASH = "hash";

    private FeedFetcher fetcher;
    private MadnessFeedConfiguration config;
    private FeedRefreshWorker worker;

    @BeforeEach
    void setUp() {
        fetcher = Mockito.mock(FeedFetcher.class);
        config = Mockito.mock(MadnessFeedConfiguration.class, Mockito.RETURNS_DEEP_STUBS);
        Mockito.when(config.feedRefresh().maxInterval()).thenReturn(Duration.ofHours(1));
        Mockito.when(config.database().cleanup().maxFeedCapacity()).thenReturn(0);
        Mockito.when(config.database().cleanup().entriesMaxAge()).thenReturn(Duration.ZERO);

        worker =
                new FeedRefreshWorker(
                        Mockito.mock(FeedRefreshIntervalCalculator.class),
                        fetcher,
                        config,
                        new MetricRegistry());
    }

    @Test
    void firstRefreshDownloadsFullContentThenUsesConditionalRequests() throws Exception {
        Mockito.when(
                        fetcher.fetch(
                                Mockito.eq(URL),
                                Mockito.eq(false),
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.any()))
                .thenReturn(result());

        worker.update(feed());
        worker.update(feed());

        Mockito.verify(fetcher).fetch(URL, false, null, null, HASH);
        Mockito.verify(fetcher).fetch(URL, false, LAST_MODIFIED, ETAG, HASH);
    }

    @Test
    void notModifiedResponsesDoNotPostponeTheNextFullDownload() throws Exception {
        Mockito.when(fetcher.fetch(URL, false, null, null, HASH))
                .thenThrow(new NotModifiedException("content hash not modified"));

        // the full content was downloaded and is unchanged: next request is conditional
        worker.update(feed());
        Mockito.when(fetcher.fetch(URL, false, LAST_MODIFIED, ETAG, HASH))
                .thenThrow(new NotModifiedException("'304 - not modified' http code received"));
        worker.update(feed());
        worker.update(feed());

        Mockito.verify(fetcher, Mockito.times(1)).fetch(URL, false, null, null, HASH);
        Mockito.verify(fetcher, Mockito.times(2)).fetch(URL, false, LAST_MODIFIED, ETAG, HASH);
    }

    @Test
    void fullContentIsDownloadedOncePerMaxInterval() throws Exception {
        Mockito.when(config.feedRefresh().maxInterval()).thenReturn(Duration.ZERO);
        Mockito.when(
                        fetcher.fetch(
                                Mockito.eq(URL),
                                Mockito.eq(false),
                                Mockito.any(),
                                Mockito.any(),
                                Mockito.any()))
                .thenReturn(result());

        worker.update(feed());
        worker.update(feed());

        Mockito.verify(fetcher, Mockito.times(2)).fetch(URL, false, null, null, HASH);
        Mockito.verify(fetcher, Mockito.never()).fetch(URL, false, LAST_MODIFIED, ETAG, HASH);
    }

    private static Feed feed() {
        Feed feed = new Feed();
        feed.setId(1L);
        feed.setUrl(URL);
        feed.setLastModifiedHeader(LAST_MODIFIED);
        feed.setEtagHeader(ETAG);
        feed.setLastContentHash(HASH);
        return feed;
    }

    private static FeedFetcherResult result() {
        FeedParserResult parsed =
                new FeedParserResult(
                        "title", URL, null, Instant.now(), null, Instant.now(), List.of());
        return new FeedFetcherResult(parsed, URL, LAST_MODIFIED, ETAG, "new-hash", Duration.ZERO);
    }
}
