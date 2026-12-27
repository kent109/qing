package com.gemform.qing.domain.lyric;

/**
 * 歌词搜索查询值对象：空白归一化 + 业务校验。
 *
 * <p>artist 与 title 至少一项非空白（否则 {@link LyricsParameterException}）；limit 缺省 {@link #DEFAULT_LIMIT}，范围
 * [{@link #MIN_LIMIT}, {@link #MAX_LIMIT}]；artist/title 长度上限 {@link #MAX_TEXT_LENGTH}。通用参数违规抛
 * {@link CommonParameterException}。
 */
public record SearchQuery(String artist, String title, int limit) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 50;
    public static final int MAX_TEXT_LENGTH = 200;

    public static SearchQuery of(String artist, String title, Integer limit) {
        String normalizedArtist = artist == null ? "" : artist.trim();
        String normalizedTitle = title == null ? "" : title.trim();
        if (normalizedArtist.isEmpty() && normalizedTitle.isEmpty()) {
            throw new LyricsParameterException("artist and title must not both be blank");
        }
        if (normalizedArtist.length() > MAX_TEXT_LENGTH
                || normalizedTitle.length() > MAX_TEXT_LENGTH) {
            throw new CommonParameterException("artist or title exceeds max length");
        }
        int resolvedLimit = limit == null ? DEFAULT_LIMIT : limit;
        if (resolvedLimit < MIN_LIMIT || resolvedLimit > MAX_LIMIT) {
            throw new CommonParameterException("limit out of range: " + resolvedLimit);
        }
        return new SearchQuery(normalizedArtist, normalizedTitle, resolvedLimit);
    }
}
