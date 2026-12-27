package com.gemform.qing.interfaces.common;

/** 错误信息三字段（与 Android values-en 文案对齐）。 */
public record ErrorInfo(String errCode, String msgCn, String msgEn) {}
