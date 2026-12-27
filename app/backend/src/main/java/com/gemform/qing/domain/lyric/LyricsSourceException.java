package com.gemform.qing.domain.lyric;

/** 上游歌词源失败异常，映射 HTTP 503 / LYRIC_1102；message 不得包含歌词正文。 */
public class LyricsSourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public LyricsSourceException(String message) {
        super(message);
    }

    public LyricsSourceException(String message, Throwable cause) {
        super(message, cause);
    }
}
