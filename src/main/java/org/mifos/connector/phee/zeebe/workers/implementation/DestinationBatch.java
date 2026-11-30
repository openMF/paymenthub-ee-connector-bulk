package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.mifos.connector.phee.zeebe.ZeebeVariables.DEBULKINGDFSPID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.DESTINATION_BATCH_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.DESTINATION_TENANT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TENANT_ID;

import java.util.Map;
import java.util.Optional;

/**
 * The batch the hand-off created in bulk-processor, and the tenant it was created under (PHEE-412). Its summary and
 * detail are read from the Operations app as that tenant: the hand-off posts under the debulking DFSP, which a payment
 * mode can set to a tenant other than the submitting one. There is no fallback to the source batch: without a
 * destination batch the hand-off didn't start, and the source batch's figures are other sub-batches'.
 */
record DestinationBatch(String batchId, String tenant) {

    static Optional<DestinationBatch> of(Map<String, Object> variables) {
        Object batchId = variables.get(DESTINATION_BATCH_ID);
        if (batchId == null || batchId.toString().isBlank()) {
            return Optional.empty();
        }
        Object tenant = firstPresent(variables.get(DESTINATION_TENANT), variables.get(DEBULKINGDFSPID), variables.get(TENANT_ID));
        return Optional.of(new DestinationBatch(batchId.toString(), tenant == null ? null : tenant.toString()));
    }

    private static Object firstPresent(Object... values) {
        for (Object value : values) {
            if (value != null && !value.toString().isBlank()) {
                return value;
            }
        }
        return null;
    }
}
