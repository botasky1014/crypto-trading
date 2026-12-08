package com.cryptotrading.common.audit.samples.controller;

import com.cryptotrading.common.audit.Audited;

/** Counter-example: @Audited outside service.impl. */
public class AuditedController {

    @Audited(action = "ORDER_CANCEL", resourceType = "ORDER", resourceId = "#id")
    public void cancel(long id) {}
}
