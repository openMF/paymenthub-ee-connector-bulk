package org.mifos.connector.phee.zeebe.workers.implementation;

import org.mifos.connector.phee.config.OperationsAppProperties;
import org.mifos.connector.phee.config.HandOffTargets;
import org.mifos.connector.phee.config.OperationsAppTokens;
import org.mifos.connector.phee.schema.BatchDTO;
import org.mifos.connector.phee.zeebe.workers.BaseWorker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;
import java.util.Optional;

import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_SUMMARY_SUCCESS;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.COMPLETED_AMOUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.COMPLETED_TRANSACTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.COMPLETION_RATE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.CURRENT_RETRY_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_CODE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_DESCRIPTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FAILED_AMOUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FAILED_TRANSACTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.MAX_RETRY_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ONGOING_AMOUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ONGOING_TRANSACTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TENANT_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TOTAL_AMOUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TOTAL_TRANSACTION;
import static org.mifos.connector.phee.zeebe.workers.Worker.BATCH_SUMMARY;


@Component
public class BatchSummaryWorker extends BaseWorker {

    @Value("${config.completion-threshold-check.max-retry-count}")
    public int maxRetryCount;
    @Autowired
    private OperationsAppProperties operationsAppProperties;

    @Autowired
    private OperationsAppTokens operationsAppTokens;

    @Autowired
    private HandOffTargets handOffTargets;

    /** The verifying RestTemplate: this call carries the tenant's token (PHEE-486). */
    @Autowired
    private RestTemplate restTemplate;

    @Override
    public void setup() {
        logger.info("## generating " + BATCH_SUMMARY + "zeebe worker");
        newWorker(BATCH_SUMMARY, (client, job)->{
            Map<String, Object> variables = job.getVariablesAsMap();
            int currentRetryCount = (int) variables.getOrDefault(CURRENT_RETRY_COUNT, 1);

            Optional<DestinationBatch> destination = DestinationBatch.of(variables);
            if (destination.isEmpty()) {
                // the hand-off didn't start: nothing to summarise, and no point retrying
                variables.put(BATCH_SUMMARY_SUCCESS, false);
                variables.put(MAX_RETRY_COUNT, maxRetryCount);
                variables.put(CURRENT_RETRY_COUNT, maxRetryCount + 1);
                variables.put(ERROR_CODE, NO_DESTINATION_BATCH);
                variables.put(ERROR_DESCRIPTION, "No destination batch: the hand-off to bulk-processor did not start");
                client.newCompleteCommand(job.getKey()).variables(variables).send();
                return;
            }
            String batchId = destination.get().batchId();
            SummaryResponse summary = callApi(batchId, destination.get().tenant());
            BatchDTO batchDTO = summary.batch();
            logger.info("Batch Summary: {}", objectMapper.writeValueAsString(batchDTO));

            variables.put(MAX_RETRY_COUNT, maxRetryCount);
            long finishedBefore = variables.get(FINISHED_ROWS) == null ? 0 : Long.parseLong(String.valueOf(variables.get(FINISHED_ROWS)));
            long finishedNow = finishedRows(batchDTO);
            // the most finished so far: a summary that dips, or fails, and comes back hasn't made progress
            variables.put(FINISHED_ROWS, Math.max(finishedBefore, finishedNow));
            if (countsAsAttempt(batchDTO, finishedBefore)) {
                currentRetryCount++;
            }
            variables.put(CURRENT_RETRY_COUNT, currentRetryCount);

            if (hasRows(batchDTO)) {
                variables.put(ONGOING_TRANSACTION, batchDTO.getOngoing());
                variables.put(FAILED_TRANSACTION, batchDTO.getFailed());
                variables.put(TOTAL_TRANSACTION, batchDTO.getTotal());
                variables.put(COMPLETED_TRANSACTION, batchDTO.getSuccessful());
                variables.put(ONGOING_AMOUNT, batchDTO.getPendingAmount());
                variables.put(FAILED_AMOUNT, batchDTO.getFailedAmount());
                variables.put(COMPLETED_AMOUNT, batchDTO.getSuccessfulAmount());
                variables.put(TOTAL_AMOUNT, batchDTO.getTotalAmount());
                long percentage = (long)(((double)
                        (batchDTO.getSuccessful() + batchDTO.getFailed()) / batchDTO.getTotal()) * 100);
                variables.put(COMPLETION_RATE, percentage);
                // the details are read once, so only when every row is paid or failed: read earlier, rows still
                // being paid got no outcome (PHEE-486)
                boolean finished = isFinished(batchDTO);
                variables.put(BATCH_SUMMARY_SUCCESS, finished);
                if (finished) {
                    // an earlier poll's reason doesn't belong to a hand-off that finished
                    variables.put(ERROR_CODE, null);
                    variables.put(ERROR_DESCRIPTION, null);
                } else {
                    variables.put(ERROR_CODE, STILL_PAYING);
                    variables.put(ERROR_DESCRIPTION, "The paying bank's batch " + batchId + " has " + batchDTO.getOngoing()
                            + " of " + batchDTO.getTotal() + " transfers still ongoing");
                    logger.info("Batch {} still paying: {} of {} finished, {} before; polls without progress {} of {}", batchId,
                            finishedNow, batchDTO.getTotal(), finishedBefore, currentRetryCount - 1, maxRetryCount);
                }
            } else {
                // The BPMN's retry gateway tests batchSummarySuccess = false; leaving it unset matches no flow.
                String errorCode = summary.errorCode() != null ? summary.errorCode() : NO_SUMMARY;
                String errorDescription = summary.errorDescription() != null ? summary.errorDescription()
                        : "The Operations app has no transactions for batch " + batchId;
                variables.put(BATCH_SUMMARY_SUCCESS, false);
                variables.put(ERROR_CODE, errorCode);
                variables.put(ERROR_DESCRIPTION, errorDescription);
                logger.warn("Batch summary unavailable for batch {} (attempt {} of {}): {}, {}", batchId,
                        currentRetryCount - 1, maxRetryCount, errorCode, errorDescription);
            }

            client.newCompleteCommand(job.getKey()).variables(variables).send();
        });
    }

    /** The summary, or why there is none. */
    public record SummaryResponse(BatchDTO batch, String errorCode, String errorDescription) {
    }

    static final String NO_SUMMARY = "BATCH_SUMMARY_EMPTY";
    static final String STILL_PAYING = "BATCH_STILL_PAYING";

    /** The workflow variable with the paying batch's rows finished at the last poll (PHEE-486). */
    static final String FINISHED_ROWS = "summaryFinishedRows";

    /**
     * Whether a poll counts towards the retry limit: one while the paying bank is still paying, and getting on with
     * it, doesn't; one with no row finished beyond the most so far does (PHEE-486).
     */
    static boolean countsAsAttempt(BatchDTO batch, long mostFinishedBefore) {
        return !(hasRows(batch) && finishedRows(batch) > mostFinishedBefore);
    }

    static boolean hasRows(BatchDTO batch) {
        return batch != null && batch.getTotal() != null && batch.getTotal() > 0;
    }

    /** Rows paid or failed. */
    static long finishedRows(BatchDTO batch) {
        if (batch == null) {
            return 0;
        }
        return (batch.getSuccessful() == null ? 0 : batch.getSuccessful()) + (batch.getFailed() == null ? 0 : batch.getFailed());
    }

    /** Whether every row of the paying batch is paid or failed: none ongoing. */
    static boolean isFinished(BatchDTO batch) {
        return hasRows(batch) && (batch.getOngoing() == null || batch.getOngoing() == 0) && finishedRows(batch) >= batch.getTotal();
    }
    static final String NO_DESTINATION_BATCH = "NO_DESTINATION_BATCH";
    static final String SUMMARY_CALL_FAILED = "BATCH_SUMMARY_CALL_FAILED";

    public SummaryResponse callApi(String batchId, String bank) {
        // the Operations app (bff) keeps the figures the importer derives from the transfers (PHEE-486); it needs a
        // token once rest.authorization.enabled is on. The bank's own, where hand-off.banks says it is
        HandOffTargets.Target target = handOffTargets.of(bank);
        String apiUrl = UriComponentsBuilder.fromHttpUrl(target.batchSummaryUrl()).queryParam("batchId", batchId).toUriString();
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Platform-TenantId", target.tenant());
            headers.setBearerAuth(operationsAppTokens.accessToken(target));
            ResponseEntity<BatchDTO> response = restTemplate.exchange(apiUrl, HttpMethod.GET, new HttpEntity<>(headers), BatchDTO.class);
            logger.debug("Batch summary for {}: {}", batchId, response.getBody());
            return new SummaryResponse(response.getBody(), null, null);
        } catch (HttpStatusCodeException e) {
            logger.warn("Batch summary call to {} answered {}: {}", apiUrl, e.getStatusCode().value(), e.getResponseBodyAsString());
            return new SummaryResponse(null, String.valueOf(e.getStatusCode().value()),
                    "Batch summary call answered " + e.getStatusCode().value() + ": " + e.getResponseBodyAsString());
        } catch (Exception e) {
            logger.warn("Batch summary call to {} failed: {}", apiUrl, e.getMessage());
            return new SummaryResponse(null, SUMMARY_CALL_FAILED, "Batch summary call failed: " + e.getMessage());
        }
    }
}
