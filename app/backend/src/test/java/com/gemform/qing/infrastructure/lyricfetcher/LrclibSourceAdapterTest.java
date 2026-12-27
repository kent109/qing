package com.gemform.qing.infrastructure.lyricfetcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gemform.qing.domain.lyric.LyricsResult;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import com.gemform.qing.domain.lyric.SearchQuery;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * 单元测试：{@link LrclibSourceAdapter}。
 *
 * <p>适配器自建 {@code JdkClientHttpRequestFactory}，会覆盖 {@code MockRestServiceServer} 注入的请求工厂， 故按需求文档假设
 * A-7 的兜底方案改用 JDK 内置 {@link HttpServer} 在本机回环地址打桩，不连外部网络。
 */
class LrclibSourceAdapterTest {

    private static final String USER_AGENT = "Qing/1.0 (lyrics-search-proxy)";

    private static final String PAYLOAD =
            "[{\"id\":7603058,\"trackName\":\"Hey Jude\",\"artistName\":\"The Beatles\","
                    + "\"albumName\":\"Singles\",\"duration\":426.0,"
                    + "\"syncedLyrics\":\"[00:00.10] Hey Jude\"}]";

    private HttpServer server;
    private LrclibSourceAdapter adapter;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        adapter = new LrclibSourceAdapter(properties(baseUrl));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static LyricsSourceProperties properties(String baseUrl) {
        LyricsSourceProperties.Source source =
                new LyricsSourceProperties.Source(
                        "lrclib",
                        baseUrl,
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        USER_AGENT);
        return new LyricsSourceProperties("lrclib", List.of(source));
    }

    private void respond(int status, String body) {
        server.createContext("/api/search", exchange -> writeJson(exchange, status, body));
    }

    private static void writeJson(HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void search_whenRequestBuilt_usesTrackAndArtistParamsAndUserAgent() {
        List<String> paths = new CopyOnWriteArrayList<>();
        List<String> rawQueries = new CopyOnWriteArrayList<>();
        List<String> userAgents = new CopyOnWriteArrayList<>();
        server.createContext(
                "/api/search",
                exchange -> {
                    paths.add(exchange.getRequestURI().getPath());
                    rawQueries.add(exchange.getRequestURI().getRawQuery());
                    userAgents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
                    writeJson(exchange, 200, "[]");
                });

        adapter.search(SearchQuery.of("The Beatles", "Hey Jude", 5));
        adapter.search(SearchQuery.of(null, "Only Title", null));

        assertThat(paths).containsOnly("/api/search");
        String firstQuery = URLDecoder.decode(rawQueries.get(0), StandardCharsets.UTF_8);
        assertThat(firstQuery).contains("track_name=Hey Jude").contains("artist_name=The Beatles");
        String secondQuery = URLDecoder.decode(rawQueries.get(1), StandardCharsets.UTF_8);
        assertThat(secondQuery).contains("track_name=Only Title").doesNotContain("artist_name");
        assertThat(userAgents).containsOnly(USER_AGENT);
    }

    @Test
    void search_whenUpstreamReturnsPayload_mapsDomainModel() {
        respond(200, PAYLOAD);

        List<LyricsResult> results = adapter.search(SearchQuery.of("The Beatles", "Hey Jude", 5));

        assertThat(results).hasSize(1);
        LyricsResult first = results.get(0);
        assertThat(first.id()).isEqualTo(7603058L);
        assertThat(first.trackName()).isEqualTo("Hey Jude");
        assertThat(first.artistName()).isEqualTo("The Beatles");
        assertThat(first.albumName()).isEqualTo("Singles");
        assertThat(first.duration()).isEqualTo(426.0);
        assertThat(first.syncedLyrics()).isEqualTo("[00:00.10] Hey Jude");
    }

    @Test
    void search_whenUpstreamReturnsEmptyArray_returnsEmpty() {
        respond(200, "[]");

        List<LyricsResult> results = adapter.search(SearchQuery.of(null, "Hey Jude", null));

        assertThat(results).isEmpty();
    }

    @Test
    void search_whenUpstreamFails_throwsLyricsSourceException() {
        respond(500, "{\"error\":\"boom\"}");

        assertThatThrownBy(() -> adapter.search(SearchQuery.of("artist", "title", null)))
                .isInstanceOf(LyricsSourceException.class);
    }

    @Test
    void search_whenUpstreamIoFails_throwsLyricsSourceException() {
        LrclibSourceAdapter unreachable = new LrclibSourceAdapter(properties("http://127.0.0.1:1"));

        assertThatThrownBy(() -> unreachable.search(SearchQuery.of("artist", "title", null)))
                .isInstanceOf(LyricsSourceException.class);
    }

    @Test
    void search_whenPayloadHasUnknownFields_ignoresThem() {
        String payload =
                "[{\"id\":1,\"trackName\":\"T\",\"artistName\":\"A\",\"albumName\":\"B\","
                        + "\"duration\":1.5,\"instrumental\":false,\"hasWordSync\":true,"
                        + "\"plainLyrics\":\"plain text\",\"lyricsfile\":\"file.lrc\","
                        + "\"syncedLyrics\":\"[00:01] x\"}]";
        respond(200, payload);

        List<LyricsResult> results = adapter.search(SearchQuery.of("A", "T", null));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).syncedLyrics()).isEqualTo("[00:01] x");
    }

    @Test
    void search_whenUpstreamFails_logsContextWithoutLyrics() {
        Logger logger = (Logger) LoggerFactory.getLogger(LrclibSourceAdapter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            respond(500, "{\"syncedLyrics\":\"SECRET-LYRICS\"}");

            assertThatThrownBy(() -> adapter.search(SearchQuery.of("The Beatles", "Hey Jude", 7)))
                    .isInstanceOf(LyricsSourceException.class);

            assertThat(appender.list).isNotEmpty();
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            String message = event.getFormattedMessage();
            assertThat(message).contains("The Beatles").contains("Hey Jude").contains("limit=7");
            assertThat(message).doesNotContain("SECRET-LYRICS");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void search_whenBaseUrlHasTrailingSlash_usesSingleSlashPath() {
        List<String> paths = new CopyOnWriteArrayList<>();
        server.createContext(
                "/api/search",
                exchange -> {
                    paths.add(exchange.getRequestURI().getPath());
                    writeJson(exchange, 200, PAYLOAD);
                });
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        LrclibSourceAdapter slashed = new LrclibSourceAdapter(properties(baseUrl));

        List<LyricsResult> results = slashed.search(SearchQuery.of("The Beatles", "Hey Jude", 5));

        assertThat(paths).containsExactly("/api/search");
        assertThat(results).hasSize(1);
        assertThat(results.get(0).trackName()).isEqualTo("Hey Jude");
    }
}
