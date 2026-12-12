package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Summary and detail read the batch the hand-off created, as the tenant it was created under (PHEE-486). */
class DestinationBatchTest {

    private static Map<String, Object> variables(Object... keysAndValues) {
        Map<String, Object> v = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            v.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return v;
    }

    @Test
    void theHandOffsBatchIsReadAsTheDebulkingTenant() {
        assertThat(DestinationBatch.of(variables("batchId", "parent", "tenantId", "greenbank", "destinationBatchId", "dest",
                "destinationTenant", "bluebank"))).contains(new DestinationBatch("dest", "bluebank"));
        // a process that recorded only the debulking DFSP
        assertThat(DestinationBatch.of(variables("tenantId", "greenbank", "destinationBatchId", "dest", "debulkingDfspid", "bluebank")))
                .contains(new DestinationBatch("dest", "bluebank"));
        assertThat(DestinationBatch.of(variables("tenantId", "greenbank", "destinationBatchId", "dest")))
                .contains(new DestinationBatch("dest", "greenbank"));
    }

    @Test
    void withoutAHandOffThereIsNothingToRead_notTheParentBatch() {
        assertThat(DestinationBatch.of(variables("batchId", "parent", "tenantId", "greenbank"))).isEmpty();
        assertThat(DestinationBatch.of(variables("batchId", "parent", "destinationBatchId", " "))).isEmpty();
    }
}
