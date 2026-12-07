package com.cryptotrading.ledger.model.enums;

/** Why a posting happened (design.md 5.4.1). */
public enum EntryType {
    /** PLATFORM's opening balance taken from the Alpaca account (P4-T02). */
    BALANCE_INIT,
    ALLOCATE,
    RECLAIM,
    FREEZE,
    UNFREEZE,
    TRADE,
    FEE,
    FEE_ADJUST,
    DUST,
    RECONCILE
}
