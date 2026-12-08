package com.cryptotrading.common.audit.samples.service.impl;

import com.cryptotrading.common.audit.Audited;

/** Allowed: @Audited in service.impl. */
public class AuditedServiceImpl {

    @Audited(action = "ORDER_CANCEL", resourceType = "ORDER", resourceId = "#id")
    public void cancel(long id) {}
}
