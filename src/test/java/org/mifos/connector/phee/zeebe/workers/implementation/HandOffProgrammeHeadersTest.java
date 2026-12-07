package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/** PHEE-486: the hand-off tells the paying bank which programme batch, programme and institution it pays for. */
class HandOffProgrammeHeadersTest {

    private static HttpHeaders headers(Map<String, Object> variables) {
        HttpHeaders headers = new HttpHeaders();
        BatchTransferWorker.Programme.from(variables).addTo(headers);
        return headers;
    }

    @Test
    void aGovStackProgrammeBatchSendsItsProgramme() {
        Map<String, Object> variables = new HashMap<>();
        variables.put("batchId", "programme-batch");
        variables.put("programId", "SocialWelfare");
        variables.put("registeringInstituteId", "greenbank");

        HttpHeaders headers = headers(variables);

        assertThat(headers.getFirst("X-Program-Batch-ID")).isEqualTo("programme-batch");
        assertThat(headers.getFirst("X-Program-ID")).isEqualTo("SocialWelfare");
        assertThat(headers.getFirst("X-Program-Institution-ID")).isEqualTo("greenbank");
        assertThat(headers.containsKey("X-Registering-Institution-ID")).isFalse();
    }

    @Test
    void aBatchWithNoProgrammeSendsOnlyItsBatchId() {
        Map<String, Object> variables = new HashMap<>();
        variables.put("batchId", "programme-batch");
        variables.put("programId", "SocialWelfare");
        variables.put("registeringInstituteId", " ");

        HttpHeaders headers = headers(variables);

        assertThat(headers.getFirst("X-Program-Batch-ID")).isEqualTo("programme-batch");
        assertThat(headers.containsKey("X-Program-ID")).isFalse();
        assertThat(headers.containsKey("X-Program-Institution-ID")).isFalse();
    }
}
