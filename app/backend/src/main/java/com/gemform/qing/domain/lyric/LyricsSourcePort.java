package com.gemform.qing.domain.lyric;

import java.util.List;

/** 上游歌词源端口（依赖倒置：由 infrastructure 层实现）。 */
public interface LyricsSourcePort {

    String sourceId();

    List<LyricsResult> search(SearchQuery query);
}
