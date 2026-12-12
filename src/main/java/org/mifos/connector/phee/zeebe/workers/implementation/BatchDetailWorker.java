package org.mifos.connector.phee.zeebe.workers.implementation;

import org.apache.camel.Exchange;
import org.apache.camel.support.DefaultExchange;
import org.mifos.connector.phee.camel.routes.RouteId;
import org.mifos.connector.phee.file.FileTransferService;
import org.mifos.connector.phee.zeebe.workers.BaseWorker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_DETAIL_SUCCESS;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.COMPLETED_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.CURRENT_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_CODE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_DESCRIPTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FAILED_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FILE_NAME;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.HAND_OFF_OUTCOMES_FILE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ONGOING_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.PAGE_NO;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.PAGE_SIZE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_ERROR_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_PARTIES_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_STATUS_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TENANT_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TOTAL_TRANSACTION;
import static org.mifos.connector.phee.zeebe.workers.Worker.BATCH_DETAILS;


@Component
public class BatchDetailWorker extends BaseWorker {

    /** Rows per page when the workflow sets no pageSize; it was 5. */
    static final int DEFAULT_PAGE_SIZE = 100;

    /** A bound on the pages one job reads, so a bff that keeps answering doesn't keep the job forever. */
    static final int MAX_PAGES = 1000;

    /**
     * How long one job may run: every page is read in it, up to {@link #MAX_PAGES}. Zeebe's default of 5 minutes handed
     * a long read to another worker while the first was still reading.
     */
    static final java.time.Duration JOB_TIMEOUT = java.time.Duration.ofMinutes(30);

    @Autowired
    @Qualifier("awsStorage")
    private FileTransferService fileTransferService;

    @Value("${application.bucket-name}")
    private String bucketName;

    /** How long Zeebe waits before retrying a read whose page failed. */
    static final java.time.Duration RETRY_BACKOFF = java.time.Duration.ofSeconds(30);

    /** Whether to read another page: the last one had rows, fewer than the total are read, and the bound isn't reached. */
    static boolean morePages(int readOnPage, int readSoFar, int total, int pagesRead) {
        return readOnPage > 0 && readSoFar < total && pagesRead < MAX_PAGES;
    }

    @Override
    public void setup() {
        logger.info("## generating {} zeebe worker", BATCH_DETAILS );
        newWorker(BATCH_DETAILS, (client, job) -> {
            logger.info("Job '{}' started from process '{}' with key {}", job.getType(), job.getBpmnProcessId(), job.getKey());
            Map<String, Object> variables = job.getVariablesAsMap();

            int pageSize = (int) variables.getOrDefault(PAGE_SIZE, DEFAULT_PAGE_SIZE);
            int totalTransactions = variables.get(TOTAL_TRANSACTION) == null ? 0
                    : Integer.parseInt(String.valueOf(variables.get(TOTAL_TRANSACTION)));

            Optional<DestinationBatch> destination = DestinationBatch.of(variables);
            if (destination.isEmpty()) {
                variables.put(BATCH_DETAIL_SUCCESS, false);
                variables.put(ERROR_CODE, "NO_DESTINATION_BATCH");
                variables.put(ERROR_DESCRIPTION, "No destination batch: the hand-off to bulk-processor did not start");
                client.newCompleteCommand(job.getKey()).variables(variables).send().join();
                return;
            }
            // Every page, in this one job: the BPMN runs batchDetails once, and one page of 5 was all that was read, so
            // rows past the fifth got no outcome (PHEE-486). From page 1 with nothing counted, so a retried job reads
            // the same.
            Exchange exchange = new DefaultExchange(camelContext);
            // the batch the hand-off created, read as the tenant it was created under (PHEE-486)
            exchange.setProperty(BATCH_ID, destination.get().batchId());
            exchange.setProperty(PAGE_SIZE, pageSize);
            exchange.setProperty(TENANT_ID, destination.get().tenant());
            exchange.setProperty(TOTAL_TRANSACTION, totalTransactions);
            exchange.setProperty(CURRENT_TRANSACTION_COUNT, 0);
            exchange.setProperty(COMPLETED_TRANSACTION_COUNT, 0);
            exchange.setProperty(FAILED_TRANSACTION_COUNT, 0);
            exchange.setProperty(ONGOING_TRANSACTION_COUNT, 0);
            exchange.setProperty(FILE_NAME, variables.get(FILE_NAME));
            exchange.setProperty(REQUEST_ID_STATUS_MAP, new HashMap<String, String>());
            exchange.setProperty(REQUEST_ID_ERROR_MAP, new HashMap<String, String>());
            exchange.setProperty(REQUEST_ID_PARTIES_MAP, new HashMap<String, Map<String, String>>());

            boolean isReconciliationSuccess;
            int pageNumber = 1;
            while (true) {
                int readBefore = Integer.parseInt(String.valueOf(exchange.getProperty(CURRENT_TRANSACTION_COUNT)));
                exchange.setProperty(PAGE_NO, pageNumber);
                sendToCamelRoute(RouteId.BATCH_DETAIL, exchange);
                Boolean reconciliationResult = exchange.getProperty(BATCH_DETAIL_SUCCESS, Boolean.class);
                isReconciliationSuccess = reconciliationResult != null && reconciliationResult;
                int read = Integer.parseInt(String.valueOf(exchange.getProperty(CURRENT_TRANSACTION_COUNT)));
                if (!isReconciliationSuccess || !morePages(read - readBefore, read, totalTransactions, pageNumber)) {
                    break;
                }
                pageNumber++;
            }
            if (!isReconciliationSuccess && exchange.getProperty(ERROR_CODE) != null) {
                // the bff didn't answer a page (an HTTP error or no answer): it may next time, and the read starts again
                // from page 1. Completing the job here ended the hand-off as failed, and the paying bank's paid rows were
                // then closed as failed at the programme bank; Zeebe raises an incident once the retries are spent
                String reason = "Batch detail page " + pageNumber + " of batch " + destination.get().batchId() + " failed: "
                        + exchange.getProperty(ERROR_CODE) + " " + exchange.getProperty(ERROR_DESCRIPTION);
                logger.warn("{}; job {} retried ({} retries left)", reason, job.getKey(), job.getRetries() - 1);
                client.newFailCommand(job.getKey()).retries(Math.max(job.getRetries() - 1, 0)).retryBackoff(RETRY_BACKOFF)
                        .errorMessage(reason).send().join();
                return;
            }
            Map<?, ?> outcomes = (Map<?, ?>) exchange.getProperty(REQUEST_ID_STATUS_MAP);
            int distinctRows = outcomes == null ? 0 : outcomes.size();
            if (isReconciliationSuccess && distinctRows < totalTransactions) {
                // an empty page or the page limit before the total, or a row on two pages and another on none (the bff's
                // pages aren't sorted): rows would have no outcome
                isReconciliationSuccess = false;
                exchange.setProperty(ERROR_CODE, "BATCH_DETAIL_INCOMPLETE");
                exchange.setProperty(ERROR_DESCRIPTION, "Read " + distinctRows + " distinct of " + totalTransactions + " transfers ("
                        + exchange.getProperty(CURRENT_TRANSACTION_COUNT) + " rows) of batch " + destination.get().batchId());
            }

            if (!isReconciliationSuccess) {
                variables.put(ERROR_CODE, exchange.getProperty(ERROR_CODE));
                variables.put(ERROR_DESCRIPTION, exchange.getProperty(ERROR_DESCRIPTION));
            }
            else{
                exchange.setProperty(BATCH_DETAIL_SUCCESS, true);
                exchange.setProperty(FILE_NAME, variables.get(FILE_NAME));
                sendToCamelRoute(RouteId.UPLOAD_RESULT_FILE, exchange);
            }

            variables.put(BATCH_DETAIL_SUCCESS, isReconciliationSuccess);
            variables.put(CURRENT_TRANSACTION_COUNT, exchange.getProperty(CURRENT_TRANSACTION_COUNT));
            variables.put(COMPLETED_TRANSACTION_COUNT, exchange.getProperty(COMPLETED_TRANSACTION_COUNT));
            variables.put(FAILED_TRANSACTION_COUNT, exchange.getProperty(FAILED_TRANSACTION_COUNT));
            variables.put(ONGOING_TRANSACTION_COUNT, exchange.getProperty(ONGOING_TRANSACTION_COUNT));
            variables.put(PAGE_NO, pageNumber + 1);
            // the outcomes go in a file and the job names it: as variables, a large hand-off's didn't fit one message
            variables.remove(REQUEST_ID_STATUS_MAP);
            variables.remove(REQUEST_ID_ERROR_MAP);
            variables.remove(REQUEST_ID_PARTIES_MAP);
            if (outcomes != null && !outcomes.isEmpty()) {
                variables.put(HAND_OFF_OUTCOMES_FILE, uploadOutcomes((String) variables.get(FILE_NAME), exchange));
            }

            client.newCompleteCommand(job.getKey()).variables(variables).send().join();
        }, JOB_TIMEOUT);

    }

    /** Writes the rows' outcomes to the bucket and returns the file's name; a failure fails the job, which is retried. */
    private String uploadOutcomes(String subBatchFile, Exchange exchange) throws IOException {
        String name = HandOffOutcomes.fileName(subBatchFile);
        // in a directory of its own, deleted whether the upload worked or not: the file holds payers and payees
        java.nio.file.Path dir = Files.createTempDirectory("outcomes");
        File file = dir.resolve(name).toFile();
        try {
            Files.writeString(file.toPath(), HandOffOutcomes.json(objectMapper, (Map<?, ?>) exchange.getProperty(REQUEST_ID_STATUS_MAP),
                    (Map<?, ?>) exchange.getProperty(REQUEST_ID_ERROR_MAP), (Map<?, ?>) exchange.getProperty(REQUEST_ID_PARTIES_MAP)),
                    StandardCharsets.UTF_8);
            return fileTransferService.uploadFile(file, bucketName);
        } finally {
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(dir);
        }
    }
}
