package com.cryptotrading.account.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The admin config API (design.md 5.10, P6-T05): Nacos account {@code config-admin}, which may read and write only
 * the managed business configs. Set in application.yml, not in Nacos: an admin editing {@code account.yaml} must not
 * be able to widen the list of configs the API manages.
 */
@Getter
@Setter
@ConfigurationProperties(ConfigAdminProperties.PREFIX)
public class ConfigAdminProperties {

    public static final String PREFIX = "account.config-admin";

    /**
     * Off in the k8s-native experiment (P9-T08): the configuration is in ConfigMaps there, so the API answers
     * CONFIG_SERVICE_UNAVAILABLE instead of changing Nacos, which no service reads.
     */
    private boolean enabled = true;

    /** {@code host:port} of Nacos. */
    private String serverAddr = "127.0.0.1:8848";

    /** Context path of the Nacos server. */
    private String contextPath = "/nacos";

    private String namespace = "dev";

    private String group = "DEFAULT_GROUP";

    private String username = "config-admin";

    /** From .env.local ({@code NACOS_CONFIG_ADMIN_PASSWORD}). */
    private String password = "";

    /** The Data IDs the API lists, shows and changes; any other is refused with CONFIG_NOT_MANAGED. */
    private List<String> managedDataIds = new ArrayList<>();

    /** Connect and read timeout of a Nacos call. */
    private Duration timeout = Duration.ofSeconds(5);
}
