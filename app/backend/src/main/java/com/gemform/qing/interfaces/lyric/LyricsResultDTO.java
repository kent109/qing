package com.gemform.qing.interfaces.lyric;

import com.gemform.qing.domain.lyric.LyricsResult;

/** 歌词搜索结果出参 DTO（六字段，不含 plainLyrics）。 */
public record LyricsResultDTO(
        long id,
        String trackName,
        String artistName,
        String albumName,
        double duration,
        String syncedLyrics) {

    public static LyricsResultDTO from(LyricsResult result) {
        return new LyricsResultDTO(
                result.id(),
                result.trackName(),
                result.artistName(),
                result.albumName(),
                result.duration(),
                result.syncedLyrics());
    }
}
