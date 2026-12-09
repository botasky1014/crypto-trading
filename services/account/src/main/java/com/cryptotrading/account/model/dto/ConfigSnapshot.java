package com.cryptotrading.account.model.dto;

/** Audit snapshot of resource type {@code CONFIG} (CONFIG_UPDATE, P6-T04/T05): the whole content and its md5. */
public record ConfigSnapshot(String dataId, String md5, String content) {}
