package org.bingoscape.services;

import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tile header images come from server data, and the plugin hub lets a plugin connect only to its own server:
 * the cache downloads relative paths (from the configured Server URL) and https URLs on bingoscape.org, and
 * nothing else.
 */
public class TileImageCacheTest {
    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private HttpServer localServer;

    @After
    public void tearDown() {
        executor.shutdownNow();
        if (localServer != null) {
            localServer.stop(0);
        }
    }

    private TileImageCache cache() {
        return new TileImageCache(server.client(), executor, config);
    }

    private static byte[] png() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    @Test
    public void downloadsARelativePathFromTheConfiguredServer() throws Exception {
        server.respondBytes(200, png(), "image/png");

        BufferedImage image = FakeHttp.await(cache().load("/api/osrs-image/Great_Olm.png"));

        assertNotNull(image);
        assertEquals(4, image.getWidth());
        assertEquals("https://bingoscape.org/api/osrs-image/Great_Olm.png", server.lastRequest().url().toString());
    }

    @Test
    public void downloadsHttpsUrlsOnTheBingoScapeServers() throws Exception {
        server.respondBytes(200, png(), "image/png");
        TileImageCache cache = cache();

        assertNotNull(FakeHttp.await(cache.load("https://bingoscape.org/api/uploads/tiles/whip.png")));
        assertNotNull(FakeHttp.await(cache.load("https://staging.bingoscape.org/api/osrs-image/Sue.png")));

        assertEquals(2, server.requests.size());
        assertEquals("staging.bingoscape.org", server.lastRequest().url().host());
    }

    @Test
    public void neverContactsAnyOtherHost() throws Exception {
        server.respondBytes(200, png(), "image/png");
        TileImageCache cache = cache();
        List<String> urls = new ArrayList<>();
        Collections.addAll(urls,
                "https://oldschool.runescape.wiki/images/Great_Olm.png",
                "//oldschool.runescape.wiki/images/Great_Olm.png",
                "http://bingoscape.org/api/osrs-image/Great_Olm.png",
                "https://bingoscape.org.evil.com/a.png",
                "https://evilbingoscape.org/a.png",
                "ftp://bingoscape.org/a.png");

        for (String url : urls) {
            assertNull(url, FakeHttp.await(cache.load(url)));
            assertNull(url, cache.getScaled(url, 32, 32));
            assertFalse(url, cache.isDownloadable(url));
        }
        cache.prefetch(urls);

        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void treatsARejectedImageAsNoImageRatherThanAFailedDownload() {
        TileImageCache cache = cache();
        String wiki = "https://oldschool.runescape.wiki/images/Great_Olm.png";

        assertFalse(cache.isDownloadable(wiki));
        assertTrue(cache.isDownloadable("/api/osrs-image/Great_Olm.png"));
        assertFalse(cache.isDownloadable(null));
        assertFalse(cache.isDownloadable("  "));
    }

    @Test
    public void doesNotFetchRelativePathsFromAnUntrustedServer() throws Exception {
        // "Allow Custom Server" lets the API key go to a developer's server, but images stay on bingoscape.org
        config.apiBaseUrl = "https://dev.example.com";
        config.allowCustomServer = true;
        server.respondBytes(200, png(), "image/png");

        assertNull(FakeHttp.await(cache().load("/api/osrs-image/Great_Olm.png")));
        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void doesNotFollowRedirects() throws Exception {
        // A real server on localhost (trusted for development). The redirect stays on it, so a followed redirect
        // would be seen here on every OS; the point is that no redirect can lead the request anywhere else.
        List<String> paths = Collections.synchronizedList(new ArrayList<>());
        localServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        int port = localServer.getAddress().getPort();
        byte[] png = png();
        localServer.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            if (exchange.getRequestURI().getPath().equals("/moved.png")) {
                exchange.getResponseHeaders().add("Location", "http://localhost:" + port + "/elsewhere.png");
                exchange.sendResponseHeaders(302, -1);
            } else {
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, png.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(png);
                }
            }
            exchange.close();
        });
        localServer.start();
        config.apiBaseUrl = "http://localhost:" + port;

        TileImageCache cache = new TileImageCache(new OkHttpClient(), executor, config);

        assertNull(FakeHttp.await(cache.load("/moved.png")));
        assertEquals(Collections.singletonList("/moved.png"), paths);
    }
}
