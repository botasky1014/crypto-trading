package com.cryptotrading.account.model.enums;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * UI language (design.md 12.4). Stored and sent as the BCP 47 tag that the frontend's locale files
 * use, e.g. {@code "zh-CN"}.
 */
public enum Language {
    ZH_CN("zh-CN"),
    EN_US("en-US");

    @EnumValue
    private final String tag;

    Language(String tag) {
        this.tag = tag;
    }

    @JsonValue
    public String tag() {
        return tag;
    }
}
