package com.gemform.qing.application.lyric;

import com.gemform.qing.domain.lyric.LyricsResult;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import com.gemform.qing.domain.lyric.LyricsSourcePort;
import com.gemform.qing.domain.lyric.SearchQuery;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** {@link LyricsSearchService} 默认实现：选源 → 过滤空 syncedLyrics → limit 截断。 */
@Service
public class LyricsSearchServiceImpl implements LyricsSearchService {

    private final List<LyricsSourcePort> sources;
    private final String defaultSourceId;

    public LyricsSearchServiceImpl(
            List<LyricsSourcePort> sources,
            @Value("${qing.lyrics.default-source-id}") String defaultSourceId) {
        this.sources = List.copyOf(sources);
        this.defaultSourceId = defaultSourceId;
        boolean matched =
                this.sources.stream().anyMatch(source -> source.sourceId().equals(defaultSourceId));
        if (!matched) {
            throw new IllegalStateException(
                    "no lyrics source configured for id: " + defaultSourceId);
        }
    }

    @Override
    public List<LyricsResult> search(String artist, String title, Integer limit) {
        SearchQuery query = SearchQuery.of(artist, title, limit);
        LyricsSourcePort source = resolveSource();
        return source.search(query).stream()
                .filter(result -> result.syncedLyrics() != null && !result.syncedLyrics().isBlank())
                .limit(query.limit())
                .toList();
    }

    private LyricsSourcePort resolveSource() {
        return sources.stream()
                .filter(source -> source.sourceId().equals(defaultSourceId))
                .findFirst()
                .orElseThrow(() ->
                        new LyricsSourceException("lyrics source not found: " + defaultSourceId));
    }
}
