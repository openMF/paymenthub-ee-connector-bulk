package org.mifos.connector.phee.config;

import org.springframework.stereotype.Component;

/** The target each bank's hand-off, summary and detail calls go to ({@link HandOffProperties}, PHEE-486). */
@Component
public class HandOffTargets {

    private final HandOffProperties handOff;
    private final BulkProcessorProperties bulkProcessor;
    private final OperationsAppProperties operationsApp;

    public HandOffTargets(HandOffProperties handOff, BulkProcessorProperties bulkProcessor, OperationsAppProperties operationsApp) {
        this.handOff = handOff == null ? new HandOffProperties(null) : handOff;
        this.bulkProcessor = bulkProcessor;
        this.operationsApp = operationsApp;
    }

    /**
     * A bank's target.
     *
     * @param tenant
     *            the bank's tenant at its Payment Hub, sent as {@code Platform-TenantId}
     * @param thisHub
     *            whether the hand-off goes to this Payment Hub's own bulk-processor; one elsewhere is called with its
     *            certificate checked
     */
    public record Target(String bank, String tenant, String batchTransactionUrl, String batchSummaryUrl, String batchDetailUrl,
            String authUrl, String username, String password, boolean thisHub) {

        /** Without the password, which a log line or exception message would otherwise print. */
        @Override
        public String toString() {
            return "Target[bank=" + bank + ", tenant=" + tenant + ", batchTransactionUrl=" + batchTransactionUrl + ", batchSummaryUrl="
                    + batchSummaryUrl + ", batchDetailUrl=" + batchDetailUrl + ", authUrl=" + authUrl + ", username=" + username
                    + ", password=****, thisHub=" + thisHub + "]";
        }
    }

    public Target of(String bank) {
        HandOffProperties.Bank configured = bank == null ? null : handOff.banks().get(bank);
        String bulkProcessorUrl = pick(configured == null ? null : configured.bulkProcessorUrl(), bulkProcessor.contactpoint());
        String operationsAppUrl = pick(configured == null ? null : configured.operationsAppUrl(), operationsApp.contactpoint());
        OperationsAppProperties.Endpoints endpoints = operationsApp.endpoints();
        return new Target(bank, pick(configured == null ? null : configured.tenant(), bank),
                bulkProcessorUrl + bulkProcessor.endpoints().batchTransaction(), operationsAppUrl + endpoints.batchSummary(),
                operationsAppUrl + endpoints.batchDetail(), operationsAppUrl + endpoints.auth(),
                pick(configured == null ? null : configured.username(), operationsApp.username()),
                pick(configured == null ? null : configured.password(), operationsApp.password()),
                configured == null || configured.bulkProcessorUrl() == null || configured.bulkProcessorUrl().isBlank());
    }

    private static String pick(String configured, String fallback) {
        return configured == null || configured.isBlank() ? fallback : configured;
    }
}
