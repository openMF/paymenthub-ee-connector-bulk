package org.mifos.connector.phee.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where each contracted bank is reached for a CLOSEDLOOP hand-off (PHEE-486): {@code hand-off.banks.<bank>}, with any
 * of {@code bulk-processor-url}, {@code operations-app-url}, {@code tenant}, {@code username} and {@code password}. A
 * bank not listed, and any field left out, is this Payment Hub's own: {@code bulk-processor.contactpoint},
 * {@code operations-app.contactpoint} and its credentials, with the bank's name as the tenant. So a bank on another
 * Payment Hub is configuration only.
 */
@ConfigurationProperties(prefix = "hand-off")
public record HandOffProperties(Map<String, Bank> banks) {

    public HandOffProperties {
        banks = banks == null ? Map.of() : Map.copyOf(banks);
    }

    public record Bank(String bulkProcessorUrl, String operationsAppUrl, String tenant, String username, String password) {

        /** Without the password, which a log line or exception message would otherwise print. */
        @Override
        public String toString() {
            return "Bank[bulkProcessorUrl=" + bulkProcessorUrl + ", operationsAppUrl=" + operationsAppUrl + ", tenant=" + tenant
                    + ", username=" + username + ", password=****]";
        }
    }
}
