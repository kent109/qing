package com.gemform.qing.infrastructure.lyricfetcher;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code qing.lyrics} 配置绑定：默认源 id + 多源列表。 */
@ConfigurationProperties(prefix = "qing.lyrics")
public record LyricsSourceProperties(String defaultSourceId, List<Source> sources) {

    /** 单个上游源配置。 */
    public record Source(
            String id,
            String baseUrl,
            Duration connectTimeout,
            Duration readTimeout,
            String userAgent) {}
}
