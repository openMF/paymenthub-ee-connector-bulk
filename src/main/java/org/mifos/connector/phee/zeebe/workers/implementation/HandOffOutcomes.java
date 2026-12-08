package org.mifos.connector.phee.zeebe.workers.implementation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The paying bank's outcomes of a hand-off's rows, as the file the importer reads them from (PHEE-486):
 * {@code {"statuses": {...}, "errors": {...}, "parties": {...}}}, each by request ID.
 */
final class HandOffOutcomes {

    private HandOffOutcomes() {}

    /** The outcomes file of a sub-batch file: {@code Outcomes_<name>.json}. */
    static String fileName(String subBatchFile) {
        String name = subBatchFile == null ? "unnamed" : subBatchFile;
        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".csv")) {
            name = name.substring(0, name.length() - 4);
        }
        return "Outcomes_" + name + ".json";
    }

    static String json(ObjectMapper mapper, Map<?, ?> statuses, Map<?, ?> errors, Map<?, ?> parties) throws JsonProcessingException {
        Map<String, Object> outcomes = new LinkedHashMap<>();
        outcomes.put("statuses", statuses == null ? Map.of() : statuses);
        outcomes.put("errors", errors == null ? Map.of() : errors);
        outcomes.put("parties", parties == null ? Map.of() : parties);
        return mapper.writeValueAsString(outcomes);
    }
}
