package com.gemform.qing.domain.lyric;

/**
 * 通用参数异常：limit 越界、artist/title 超长等非歌词语义的参数错误。
 *
 * <p>继承 {@link LyricsParameterException}，使领域测试仍可按父类型断言；interfaces 层按具体类型把本异常 映射为 COMMON_1001，而
 * {@link LyricsParameterException} 映射为 LYRIC_1101。
 */
public class CommonParameterException extends LyricsParameterException {

    private static final long serialVersionUID = 1L;

    public CommonParameterException(String message) {
        super(message);
    }
}
