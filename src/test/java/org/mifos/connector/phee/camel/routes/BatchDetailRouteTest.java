package org.mifos.connector.phee.camel.routes;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The batch detail is read from the Operations app (bff), whose pages count from 0 (PHEE-412). */
class BatchDetailRouteTest {

    @Test
    void theWorkersFirstPageIsTheBffsPageZero() {
        assertThat(BatchDetailRoute.bffDetailUrl("http://bff/api/v1/batch/detail", "B1", 1, "5"))
                .isEqualTo("http://bff/api/v1/batch/detail?batchId=B1&pageNo=0&pageSize=5");
        assertThat(BatchDetailRoute.bffDetailUrl("http://bff/api/v1/batch/detail", "B1", 3, "5")).contains("pageNo=2");
    }
}
