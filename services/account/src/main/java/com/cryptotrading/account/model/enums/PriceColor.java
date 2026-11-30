package com.cryptotrading.account.model.enums;

/** Which color marks rising prices (design.md 12.2). */
public enum PriceColor {
    /** Red up, green down; the default. */
    RED_UP,
    /** Green up, red down. */
    GREEN_UP;

    public static final PriceColor DEFAULT = RED_UP;
}
