package com.cryptotrading.auditit;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A small service for the audit scenarios: PostgreSQL (Flyway creates wallet and audit_outbox), the default security
 * setup of common-web, Kafka through common-kafka. Outside the library's packages, as a service would be.
 */
@SpringBootApplication
public class AuditTestApplication {}
