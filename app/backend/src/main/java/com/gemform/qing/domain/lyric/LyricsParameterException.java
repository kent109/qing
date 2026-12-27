package com.gemform.qing.domain.lyric;

/** 查询参数业务异常，映射 HTTP 400 / LYRIC_1101。 */
public class LyricsParameterException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public LyricsParameterException(String message) {
        super(message);
    }

    public LyricsParameterException(String message, Throwable cause) {
        super(message, cause);
    }
}
