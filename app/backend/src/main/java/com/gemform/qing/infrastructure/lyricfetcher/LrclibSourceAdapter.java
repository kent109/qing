package com.gemform.qing.infrastructure.lyricfetcher;

import com.gemform.qing.domain.lyric.LyricsResult;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import com.gemform.qing.domain.lyric.LyricsSourcePort;
import com.gemform.qing.domain.lyric.SearchQuery;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/** lrclib 上游适配器（sourceId=lrclib）：RestClient + JdkClientHttpRequestFactory。 */
@Component
public class LrclibSourceAdapter implements LyricsSourcePort {

    private static final Logger log = LoggerFactory.getLogger(LrclibSourceAdapter.class);

    private static final String SOURCE_ID = "lrclib";

    private final RestClient client;
    private final String baseUrl;

    public LrclibSourceAdapter(LyricsSourceProperties properties) {
        LyricsSourceProperties.Source source =
                properties.sources().stream()
                        .filter(item -> SOURCE_ID.equals(item.id()))
                        .findFirst()
                        .orElseThrow(
                                () -> new IllegalStateException("lrclib source not configured"));
        this.baseUrl = normalizeBaseUrl(source.baseUrl());
        HttpClient httpClient =
                HttpClient.newBuilder().connectTimeout(source.connectTimeout()).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(source.readTimeout());
        this.client =
                RestClient.builder()
                        .baseUrl(this.baseUrl)
                        .defaultHeader("User-Agent", source.userAgent())
                        .requestFactory(requestFactory)
                        .build();
    }

    private static String normalizeBaseUrl(String baseUrl) {
        return baseUrl.replaceAll("/+$", "");
    }

    @Override
    public String sourceId() {
        return SOURCE_ID;
    }

    @Override
    public List<LyricsResult> search(SearchQuery query) {
        URI uri = buildSearchUri(query);
        try {
            LrclibRawResult[] payload =
                    client.get().uri(uri).retrieve().body(LrclibRawResult[].class);
            if (payload == null) {
                return List.of();
            }
            return Arrays.stream(payload).map(LrclibSourceAdapter::toDomain).toList();
        } catch (RestClientException exception) {
            log.warn(
                    "lyrics search failed source={} artist={} title={} limit={} cause={}",
                    SOURCE_ID,
                    query.artist(),
                    query.title(),
                    query.limit(),
                    exception.getClass().getSimpleName());
            throw new LyricsSourceException("lyrics source unavailable", exception);
        }
    }

    private URI buildSearchUri(SearchQuery query) {
        return UriComponentsBuilder.fromUriString(baseUrl)
                .path("/api/search")
                .queryParamIfPresent(
                        "track_name",
                        Optional.ofNullable(query.title()).filter(value -> !value.isBlank()))
                .queryParamIfPresent(
                        "artist_name",
                        Optional.ofNullable(query.artist()).filter(value -> !value.isBlank()))
                .build()
                .encode()
                .toUri();
    }

    private static LyricsResult toDomain(LrclibRawResult raw) {
        return new LyricsResult(
                raw.id() == null ? 0L : raw.id(),
                raw.trackName(),
                raw.artistName(),
                raw.albumName(),
                raw.duration() == null ? 0.0 : raw.duration(),
                raw.syncedLyrics());
    }
}
