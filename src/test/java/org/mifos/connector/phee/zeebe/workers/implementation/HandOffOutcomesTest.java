package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** PHEE-486: a large hand-off's outcomes didn't fit one Zeebe message, so they go in a file the importer reads. */
class HandOffOutcomesTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void theFileIsNamedAfterTheSubBatchFile() {
        assertThat(HandOffOutcomes.fileName("abc_sub-batch-redbank.csv")).isEqualTo("Outcomes_abc_sub-batch-redbank.json");
        assertThat(HandOffOutcomes.fileName("plain")).isEqualTo("Outcomes_plain.json");
    }

    @Test
    void theFileHasEachRowsStatusReasonAndParties() throws Exception {
        String json = HandOffOutcomes.json(mapper, Map.of("r1", "COMPLETED", "r2", "FAILED"), Map.of("r2", "Insufficient funds"),
                Map.of("r1", Map.of("payerDfspId", "redbank", "payeePartyId", "0423810478")));

        JsonNode node = mapper.readTree(json);
        assertThat(node.at("/statuses/r2").asText()).isEqualTo("FAILED");
        assertThat(node.at("/errors/r2").asText()).isEqualTo("Insufficient funds");
        assertThat(node.at("/parties/r1/payerDfspId").asText()).isEqualTo("redbank");
    }

    @Test
    void missingMapsAreEmptyObjects() throws Exception {
        JsonNode node = mapper.readTree(HandOffOutcomes.json(mapper, Map.of("r1", "COMPLETED"), null, null));

        assertThat(node.get("errors").isObject()).isTrue();
        assertThat(node.get("parties").isObject()).isTrue();
    }
}
