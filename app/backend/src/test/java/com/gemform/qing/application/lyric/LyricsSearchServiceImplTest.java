package com.gemform.qing.application.lyric;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gemform.qing.domain.lyric.LyricsParameterException;
import com.gemform.qing.domain.lyric.LyricsResult;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import com.gemform.qing.domain.lyric.LyricsSourcePort;
import com.gemform.qing.domain.lyric.SearchQuery;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 单元测试：{@link LyricsSearchServiceImpl} 的用例编排。 */
class LyricsSearchServiceImplTest {

    private static final String DEFAULT_SOURCE_ID = "lrclib";

    private static LyricsSourcePort sourceWithId(String sourceId) {
        LyricsSourcePort port = mock(LyricsSourcePort.class);
        when(port.sourceId()).thenReturn(sourceId);
        return port;
    }

    private static LyricsResult result(long id, String trackName, String syncedLyrics) {
        return new LyricsResult(id, trackName, "artist", "album", 100.0, syncedLyrics);
    }

    private static LyricsSearchServiceImpl serviceOf(LyricsSourcePort... sources) {
        return new LyricsSearchServiceImpl(List.of(sources), DEFAULT_SOURCE_ID);
    }

    @Test
    void search_whenBothBlank_throwsLyricsParameterException() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        LyricsSearchServiceImpl service = serviceOf(source);

        assertThatThrownBy(() -> service.search("   ", "", null))
                .isInstanceOf(LyricsParameterException.class);
        verify(source, never()).search(any());
    }

    @Test
    void search_whenLimitOutOfRange_throwsLyricsParameterException() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        LyricsSearchServiceImpl service = serviceOf(source);

        assertThatThrownBy(() -> service.search("artist", "title", 0))
                .isInstanceOf(LyricsParameterException.class);
        assertThatThrownBy(() -> service.search("artist", "title", 51))
                .isInstanceOf(LyricsParameterException.class);
    }

    @Test
    void search_whenLimitNull_usesDefault20() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        when(source.search(any())).thenReturn(List.of());
        LyricsSearchServiceImpl service = serviceOf(source);

        service.search("artist", "title", null);

        ArgumentCaptor<SearchQuery> captor = ArgumentCaptor.forClass(SearchQuery.class);
        verify(source).search(captor.capture());
        assertThat(captor.getValue().limit()).isEqualTo(20);
    }

    @Test
    void search_whenSyncedLyricsBlank_filtersAndKeepsOrder() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        List<LyricsResult> payload =
                List.of(
                        result(1L, "first", "[00:01] first"),
                        result(2L, "blank", "   "),
                        result(3L, "null", null),
                        result(4L, "third", "[00:04] third"));
        when(source.search(any())).thenReturn(payload);
        LyricsSearchServiceImpl service = serviceOf(source);

        List<LyricsResult> results = service.search("artist", "title", 10);

        assertThat(results).extracting(LyricsResult::id).containsExactly(1L, 4L);
    }

    @Test
    void search_whenResultsExceedLimit_truncates() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        List<LyricsResult> payload =
                List.of(
                        result(1L, "a", "[00:01] a"),
                        result(2L, "b", "[00:02] b"),
                        result(3L, "c", "[00:03] c"));
        when(source.search(any())).thenReturn(payload);
        LyricsSearchServiceImpl service = serviceOf(source);

        List<LyricsResult> results = service.search("artist", "title", 2);

        assertThat(results).extracting(LyricsResult::id).containsExactly(1L, 2L);
    }

    @Test
    void search_whenSourceReturnsEmpty_returnsEmptyList() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        when(source.search(any())).thenReturn(List.of());
        LyricsSearchServiceImpl service = serviceOf(source);

        List<LyricsResult> results = service.search("artist", "title", null);

        assertThat(results).isNotNull().isEmpty();
    }

    @Test
    void search_whenSourceThrows_propagatesLyricsSourceException() {
        LyricsSourcePort source = sourceWithId(DEFAULT_SOURCE_ID);
        when(source.search(any())).thenThrow(new LyricsSourceException("boom"));
        LyricsSearchServiceImpl service = serviceOf(source);

        assertThatThrownBy(() -> service.search("artist", "title", null))
                .isInstanceOf(LyricsSourceException.class);
    }

    @Test
    void search_whenMultipleSources_selectsDefaultSource() {
        LyricsSourcePort lrclib = sourceWithId("lrclib");
        LyricsSourcePort other = sourceWithId("other");
        when(lrclib.search(any())).thenReturn(List.of());
        when(other.search(any())).thenReturn(List.of());
        LyricsSearchServiceImpl service =
                new LyricsSearchServiceImpl(List.of(other, lrclib), DEFAULT_SOURCE_ID);

        service.search("artist", "title", null);

        verify(lrclib).search(any());
        verify(other, never()).search(any());
    }

    @Test
    void construct_whenDefaultSourceMissing_throwsIllegalState() {
        LyricsSourcePort other = sourceWithId("other");

        assertThatThrownBy(() -> new LyricsSearchServiceImpl(List.of(other), DEFAULT_SOURCE_ID))
                .isInstanceOf(IllegalStateException.class);
    }
}
