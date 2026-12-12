package org.mifos.connector.phee.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** PHEE-486 (design change 14): each bank's hand-off target from configuration, this Payment Hub by default. */
class HandOffTargetsTest {

    private final BulkProcessorProperties bulkProcessor = new BulkProcessorProperties("https://paymenthub-ee-bulk-processor:8443",
            new BulkProcessorProperties.Endpoints("/batchtransactions"));
    private final OperationsAppProperties operationsApp = new OperationsAppProperties("http://paymenthub-ee-bff:80", "mifos", "pw",
            new OperationsAppProperties.Endpoints("/oauth/token", "/api/v1/batch", "/api/v1/batch/detail"));

    @Test
    void aBankNotListedIsThisPaymentHubsUnderItsOwnName() {
        HandOffTargets.Target target = new HandOffTargets(new HandOffProperties(null), bulkProcessor, operationsApp).of("redbank");

        assertThat(target.tenant()).isEqualTo("redbank");
        assertThat(target.batchTransactionUrl()).isEqualTo("https://paymenthub-ee-bulk-processor:8443/batchtransactions");
        assertThat(target.batchSummaryUrl()).isEqualTo("http://paymenthub-ee-bff:80/api/v1/batch");
        assertThat(target.batchDetailUrl()).isEqualTo("http://paymenthub-ee-bff:80/api/v1/batch/detail");
        assertThat(target.authUrl()).isEqualTo("http://paymenthub-ee-bff:80/oauth/token");
        assertThat(target.username()).isEqualTo("mifos");
    }

    @Test
    void aBankOnAnotherPaymentHubIsReachedThere_asItsTenantThere_withItsCredentials() {
        HandOffProperties handOff = new HandOffProperties(Map.of("bluebank",
                new HandOffProperties.Bank("https://bp.bluebank.example", "https://ops.bluebank.example", "blue1", "programme", "secret")));

        HandOffTargets.Target target = new HandOffTargets(handOff, bulkProcessor, operationsApp).of("bluebank");

        assertThat(target.tenant()).isEqualTo("blue1");
        assertThat(target.batchTransactionUrl()).isEqualTo("https://bp.bluebank.example/batchtransactions");
        assertThat(target.batchDetailUrl()).isEqualTo("https://ops.bluebank.example/api/v1/batch/detail");
        assertThat(target.authUrl()).isEqualTo("https://ops.bluebank.example/oauth/token");
        assertThat(target.username()).isEqualTo("programme");
        assertThat(target.password()).isEqualTo("secret");
    }

    @Test
    void aFieldLeftOutIsThisPaymentHubs() {
        HandOffProperties handOff = new HandOffProperties(Map.of("bluebank", new HandOffProperties.Bank(null, "", "blue1", null, null)));

        HandOffTargets.Target target = new HandOffTargets(handOff, bulkProcessor, operationsApp).of("bluebank");

        assertThat(target.batchTransactionUrl()).isEqualTo("https://paymenthub-ee-bulk-processor:8443/batchtransactions");
        assertThat(target.batchSummaryUrl()).isEqualTo("http://paymenthub-ee-bff:80/api/v1/batch");
        assertThat(target.tenant()).isEqualTo("blue1");
        assertThat(target.password()).isEqualTo("pw");
    }

    @Test
    void theBanksBindFromProperties_asTheOperatorSetsThemFromEnvironmentVariables() {
        org.springframework.boot.context.properties.bind.Binder binder = new org.springframework.boot.context.properties.bind.Binder(
                new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(Map.of(
                        "hand-off.banks.bluebank.bulk-processor-url", "https://bp.bluebank.example",
                        "hand-off.banks.bluebank.tenant", "blue1")));

        HandOffProperties handOff = binder.bind("hand-off", HandOffProperties.class).get();

        assertThat(handOff.banks().get("bluebank").bulkProcessorUrl()).isEqualTo("https://bp.bluebank.example");
        assertThat(handOff.banks().get("bluebank").tenant()).isEqualTo("blue1");
    }

    @Test
    void onlyABankWithItsOwnBulkProcessorIsElsewhere_andNoTargetPrintsItsPassword() {
        HandOffProperties handOff = new HandOffProperties(Map.of(
                "bluebank", new HandOffProperties.Bank("https://bp.bluebank.example", null, null, "programme", "secret"),
                "redbank", new HandOffProperties.Bank(null, null, "red1", null, null)));
        HandOffTargets targets = new HandOffTargets(handOff, bulkProcessor, operationsApp);

        assertThat(targets.of("bluebank").thisHub()).isFalse();
        assertThat(targets.of("redbank").thisHub()).isTrue();
        assertThat(targets.of("greenbank").thisHub()).isTrue();
        assertThat(targets.of("bluebank").toString()).doesNotContain("secret").contains("password=****");
        assertThat(handOff.banks().get("bluebank").toString()).doesNotContain("secret");
    }
}
