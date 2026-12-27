package com.gemform.qing.domain.lyric;

/** 歌词搜索结果值对象（六字段，与 Android 现有解析字段一致）。 */
public record LyricsResult(
        long id,
        String trackName,
        String artistName,
        String albumName,
        double duration,
        String syncedLyrics) {}
