package com.gemform.qing.infrastructure.lyricfetcher;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * lrclib {@code /api/search} 响应元素；可空字段用包装类型。
 *
 * <p>显式忽略未知字段（REQ-LYRIC-014），不依赖消息转换器的 FAIL_ON_UNKNOWN_PROPERTIES 默认值。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LrclibRawResult(
        Long id,
        String trackName,
        String artistName,
        String albumName,
        Double duration,
        String syncedLyrics) {}
