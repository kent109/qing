package com.gemform.qing.interfaces.lyric;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * 歌词搜索请求 DTO（{@code @Valid @ModelAttribute} 绑定）。
 *
 * <p>字段级校验由 Bean Validation 完成；跨字段业务规则（artist 与 title 至少一项非空）由 domain {@code SearchQuery} 负责。
 */
public record LyricsSearchQueryDTO(
        @Size(max = 200) String artist,
        @Size(max = 200) String title,
        @Min(1) @Max(50) Integer limit) {}
