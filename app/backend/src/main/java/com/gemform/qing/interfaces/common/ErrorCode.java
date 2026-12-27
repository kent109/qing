package com.gemform.qing.interfaces.common;

/** 错误码单一来源：errCode 由枚举名派生，HTTP 状态码与双语文案集中定义。 */
public enum ErrorCode {
    /** 通用参数错误。 */
    COMMON_1001(400, "请求参数不合法", "Invalid request parameters"),
    /** 资源不存在。 */
    COMMON_1004(404, "资源不存在", "Resource not found"),
    /** 歌词查询参数缺失（歌手与歌名均为空白）。 */
    LYRIC_1101(400, "请至少填写歌手或歌名", "Please provide artist or title"),
    /** 歌词上游不可用。 */
    LYRIC_1102(503, "歌词服务暂不可用，请稍后重试", "Lyrics service unavailable, please try again later"),
    /** 未知系统异常。 */
    SYSTEM_1000(500, "系统繁忙，请稍后再试", "System busy, please try again later");

    private final String errCode;
    private final int status;
    private final String msgCn;
    private final String msgEn;

    ErrorCode(int status, String msgCn, String msgEn) {
        this.errCode = name();
        this.status = status;
        this.msgCn = msgCn;
        this.msgEn = msgEn;
    }

    public String errCode() {
        return errCode;
    }

    public int status() {
        return status;
    }

    public String msgCn() {
        return msgCn;
    }

    public String msgEn() {
        return msgEn;
    }

    public ErrorInfo toErrorInfo() {
        return new ErrorInfo(errCode, msgCn, msgEn);
    }
}
