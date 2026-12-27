package com.gemform.qing.application.lyric;

import com.gemform.qing.domain.lyric.LyricsResult;
import java.util.List;

/** 歌词搜索应用服务（用例编排，接口与实现分文件）。 */
public interface LyricsSearchService {

    List<LyricsResult> search(String artist, String title, Integer limit);
}
