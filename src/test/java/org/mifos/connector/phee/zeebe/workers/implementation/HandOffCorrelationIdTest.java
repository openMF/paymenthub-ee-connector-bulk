package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** PHEE-486: a retried hand-off sent a new random X-CorrelationID, so the paying bank started a second crediting batch. */
class HandOffCorrelationIdTest {

    @Test
    void everyAttemptAtOneSubBatchSendsTheSameId() {
        assertThat(BatchTransferWorker.handOffCorrelationId("programme-1", "sub-1.csv"))
                .isEqualTo(BatchTransferWorker.handOffCorrelationId("programme-1", "sub-1.csv"));
    }

    @Test
    void anotherSubBatchOrProgrammeBatchSendsAnother() {
        String id = BatchTransferWorker.handOffCorrelationId("programme-1", "sub-1.csv");

        assertThat(BatchTransferWorker.handOffCorrelationId("programme-1", "sub-2.csv")).isNotEqualTo(id);
        assertThat(BatchTransferWorker.handOffCorrelationId("programme-2", "sub-1.csv")).isNotEqualTo(id);
    }

    @Test
    void withNoProgrammeBatchEachAttemptIsNew() {
        assertThat(BatchTransferWorker.handOffCorrelationId(null, "sub-1.csv"))
                .isNotEqualTo(BatchTransferWorker.handOffCorrelationId(null, "sub-1.csv"));
    }
}
