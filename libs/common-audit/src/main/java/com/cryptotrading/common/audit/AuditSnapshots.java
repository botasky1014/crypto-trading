package com.cryptotrading.common.audit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The {@link AuditSnapshotProvider} beans by resource type. */
final class AuditSnapshots {

    private final Map<String, AuditSnapshotProvider> providers = new HashMap<>();
    private final AuditJson json;

    AuditSnapshots(List<AuditSnapshotProvider> providers, AuditJson json) {
        this.json = json;
        for (AuditSnapshotProvider provider : providers) {
            AuditSnapshotProvider previous = this.providers.put(provider.resourceType(), provider);
            if (previous != null) {
                throw new IllegalStateException("Two audit snapshot providers for resource type "
                        + provider.resourceType() + ": " + previous.getClass().getName() + ", "
                        + provider.getClass().getName());
            }
        }
    }

    /** The resource's state as masked JSON; null without an id, a provider, or the resource. */
    @Nullable
    String snapshot(String resourceType, @Nullable String resourceId) {
        if (resourceId == null) {
            return null;
        }
        AuditSnapshotProvider provider = providers.get(resourceType);
        return provider == null ? null : json.write(provider.snapshot(resourceId));
    }
}
