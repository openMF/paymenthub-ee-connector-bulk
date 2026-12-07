package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.mifos.connector.phee.schema.BatchDTO;

/**
 * A hand-off's results were read once, one page of 5, as soon as the paying batch had any rows: rows past the fifth,
 * or still being paid, got no outcome (PHEE-486).
 */
class HandOffResultsReadTest {

    private static BatchDTO batch(Long total, Long successful, Long failed, Long ongoing) {
        BatchDTO batch = new BatchDTO();
        batch.setTotal(total);
        batch.setSuccessful(successful);
        batch.setFailed(failed);
        batch.setOngoing(ongoing);
        return batch;
    }

    @Test
    void theDetailsWaitUntilEveryRowIsPaidOrFailed() {
        assertThat(BatchSummaryWorker.isFinished(batch(6L, 4L, 0L, 2L))).isFalse();
        assertThat(BatchSummaryWorker.isFinished(batch(6L, 5L, 1L, 0L))).isTrue();
        assertThat(BatchSummaryWorker.isFinished(batch(0L, 0L, 0L, 0L))).as("no rows yet").isFalse();
        assertThat(BatchSummaryWorker.isFinished(null)).isFalse();
    }

    @Test
    void aRowCountedNowhereIsntFinished() {
        // 6 rows, none reported ongoing, but only 5 paid or failed
        assertThat(BatchSummaryWorker.isFinished(batch(6L, 5L, 0L, 0L))).isFalse();
    }

    @Test
    void finishedRowsCountPaidAndFailed() {
        assertThat(BatchSummaryWorker.finishedRows(batch(6L, 4L, 1L, 1L))).isEqualTo(5L);
        assertThat(BatchSummaryWorker.finishedRows(batch(6L, null, null, 6L))).isZero();
    }

    @Test
    void everyPageIsRead_untilTheTotalOrAnEmptyPage() {
        // 6 rows at 5 a page: after page 1, page 2 is read; after it, nothing more
        assertThat(BatchDetailWorker.morePages(5, 5, 6, 1)).isTrue();
        assertThat(BatchDetailWorker.morePages(1, 6, 6, 2)).isFalse();
        assertThat(BatchDetailWorker.morePages(0, 5, 6, 2)).as("an empty page ends it").isFalse();
        assertThat(BatchDetailWorker.morePages(5, 5, 6, BatchDetailWorker.MAX_PAGES)).isFalse();
    }

    @Test
    void aPollCountsTowardsTheLimitOnlyWhenNoRowFinishedBeyondTheMostSoFar() {
        assertThat(BatchSummaryWorker.countsAsAttempt(batch(6L, 2L, 0L, 4L), 0)).as("first poll, rows paid").isFalse();
        assertThat(BatchSummaryWorker.countsAsAttempt(batch(6L, 2L, 0L, 4L), 2)).as("no progress").isTrue();
        assertThat(BatchSummaryWorker.countsAsAttempt(batch(6L, 1L, 0L, 5L), 2)).as("figures went back").isTrue();
        assertThat(BatchSummaryWorker.countsAsAttempt(batch(6L, 3L, 1L, 2L), 2)).as("progress").isFalse();
        assertThat(BatchSummaryWorker.countsAsAttempt(null, 0)).as("no summary").isTrue();
        assertThat(BatchSummaryWorker.countsAsAttempt(batch(0L, 0L, 0L, 0L), 0)).as("no rows yet").isTrue();
    }
}
