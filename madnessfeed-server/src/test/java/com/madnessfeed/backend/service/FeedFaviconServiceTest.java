package com.madnessfeed.backend.service;

import com.madnessfeed.backend.favicon.Favicon;
import com.madnessfeed.backend.favicon.FaviconFetcher;
import com.madnessfeed.backend.model.Feed;

import jakarta.ws.rs.core.MediaType;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class FeedFaviconServiceTest {

    @Mock private FaviconFetcher fetcher1;

    @Mock private FaviconFetcher fetcher2;

    private FeedFaviconService service;
    private Feed feed;

    @BeforeEach
    void init() throws IOException {
        service = new FeedFaviconService(List.of(fetcher1, fetcher2));
        feed = new Feed();
        feed.setUrl("https://example.com/feed");
    }

    @Test
    void testReturnsFirstValidFavicon() {
        byte[] iconBytes = new byte[1000];
        Favicon validFavicon = new Favicon(iconBytes, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
        Mockito.verify(fetcher1).fetch(feed);
        Mockito.verifyNoInteractions(fetcher2);
    }

    @Test
    void testFallsBackToNextFetcherWhenFirstReturnsNull() {
        byte[] iconBytes = new byte[1000];
        Favicon validFavicon = new Favicon(iconBytes, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(null);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
    }

    @Test
    void testFallsBackToNextFetcherWhenFirstReturnsTooSmallIcon() {
        byte[] tinyIcon = new byte[50];
        Favicon tinyFavicon = new Favicon(tinyIcon, "image/png");

        byte[] validIcon = new byte[1000];
        Favicon validFavicon = new Favicon(validIcon, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(tinyFavicon);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
    }

    @Test
    void testFallsBackToNextFetcherWhenFirstReturnsTooLargeIcon() {
        byte[] hugeIcon = new byte[100001];
        Favicon hugeFavicon = new Favicon(hugeIcon, "image/png");

        byte[] validIcon = new byte[1000];
        Favicon validFavicon = new Favicon(validIcon, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(hugeFavicon);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
    }

    @Test
    void testFallsBackToNextFetcherWhenFirstReturnsBlacklistedContentType() {
        byte[] iconBytes = new byte[1000];
        Favicon xmlFavicon = new Favicon(iconBytes, "application/xml");

        byte[] validIcon = new byte[1000];
        Favicon validFavicon = new Favicon(validIcon, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(xmlFavicon);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
    }

    @Test
    void testFallsBackToNextFetcherWhenFirstReturnsHtmlContentType() {
        byte[] iconBytes = new byte[1000];
        Favicon htmlFavicon = new Favicon(iconBytes, "text/html");

        byte[] validIcon = new byte[1000];
        Favicon validFavicon = new Favicon(validIcon, "image/png");

        Mockito.when(fetcher1.fetch(feed)).thenReturn(htmlFavicon);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(validFavicon);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals(validFavicon, result);
    }

    @Test
    void testRefusesContentTypesThatAreNotImages() {
        for (String contentType :
                List.of("text/xml", "application/xhtml+xml", "text/plain", "application/json")) {
            Feed otherFeed = new Feed();
            otherFeed.setUrl("https://example.com/" + contentType);
            Mockito.when(fetcher1.fetch(otherFeed))
                    .thenReturn(new Favicon(new byte[1000], contentType));
            Mockito.when(fetcher2.fetch(otherFeed)).thenReturn(null);

            Favicon result = service.fetchFavicon(otherFeed);

            Assertions.assertEquals("image/gif", result.mediaType().toString(), contentType);
        }
    }

    @Test
    void testServesGenericBinaryAsIcon() {
        Mockito.when(fetcher1.fetch(feed))
                .thenReturn(new Favicon(new byte[1000], "application/octet-stream"));

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertEquals("image/x-icon", result.mediaType().toString());
    }

    @Test
    void testReturnsDefaultFaviconWhenAllFetchersFail() {
        Mockito.when(fetcher1.fetch(feed)).thenReturn(null);
        Mockito.when(fetcher2.fetch(feed)).thenReturn(null);

        Favicon result = service.fetchFavicon(feed);

        Assertions.assertNotNull(result);
        Assertions.assertTrue(result.mediaType().isCompatible(MediaType.valueOf("image/gif")));
        Assertions.assertTrue(result.icon().length > 0);
    }

    @Test
    void testReturnsDefaultFaviconWhenNoFetchersRegistered() throws IOException {
        FeedFaviconService emptyService = new FeedFaviconService(List.of());

        Favicon result = emptyService.fetchFavicon(feed);

        Assertions.assertNotNull(result);
        Assertions.assertTrue(result.mediaType().isCompatible(MediaType.valueOf("image/gif")));
    }

    @Test
    void testCachesFavicon() {
        Favicon validFavicon = new Favicon(new byte[1000], "image/png");
        Mockito.when(fetcher1.fetch(feed)).thenReturn(validFavicon);

        Assertions.assertEquals(validFavicon, service.fetchFavicon(feed));
        Assertions.assertEquals(validFavicon, service.fetchFavicon(feed));

        Mockito.verify(fetcher1, Mockito.times(1)).fetch(feed);
    }

    @Test
    void testFetchesAgainWhenIconUrlChanges() {
        Favicon validFavicon = new Favicon(new byte[1000], "image/png");
        Mockito.when(fetcher1.fetch(feed)).thenReturn(validFavicon);

        service.fetchFavicon(feed);
        feed.setIconUrl("https://example.com/icon.png");
        service.fetchFavicon(feed);

        Mockito.verify(fetcher1, Mockito.times(2)).fetch(feed);
    }
}
