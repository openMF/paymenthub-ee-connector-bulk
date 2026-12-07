package org.mifos.connector.phee.zeebe.workers.implementation;

import org.apache.camel.Exchange;
import org.apache.camel.support.DefaultExchange;
import org.mifos.connector.phee.camel.routes.RouteId;
import org.mifos.connector.phee.zeebe.workers.BaseWorker;
import org.springframework.stereotype.Component;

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
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ONGOING_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.PAGE_NO;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.PAGE_SIZE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_ERROR_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_STATUS_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TENANT_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TOTAL_TRANSACTION;
import static org.mifos.connector.phee.zeebe.workers.Worker.BATCH_DETAILS;


@Component
public class BatchDetailWorker extends BaseWorker {

    @Override
    public void setup() {
        logger.info("## generating {} zeebe worker", BATCH_DETAILS );
        newWorker(BATCH_DETAILS, (client, job) -> {
            logger.info("Job '{}' started from process '{}' with key {}", job.getType(), job.getBpmnProcessId(), job.getKey());
            Map<String, Object> variables = job.getVariablesAsMap();

            int pageNumber = (int) variables.getOrDefault(PAGE_NO, 1);
            int pageSize = (int) variables.getOrDefault(PAGE_SIZE, 5);
            int currentTransactionCount = (int) variables.getOrDefault(CURRENT_TRANSACTION_COUNT, 0);
            int completedTransactionCount = (int) variables.getOrDefault(COMPLETED_TRANSACTION_COUNT, 0);
            int failedTransactionCount = (int) variables.getOrDefault(FAILED_TRANSACTION_COUNT, 0);
            int ongoingTransactionCount = (int) variables.getOrDefault(ONGOING_TRANSACTION_COUNT, 0);

            Optional<DestinationBatch> destination = DestinationBatch.of(variables);
            if (destination.isEmpty()) {
                variables.put(BATCH_DETAIL_SUCCESS, false);
                variables.put(ERROR_CODE, "NO_DESTINATION_BATCH");
                variables.put(ERROR_DESCRIPTION, "No destination batch: the hand-off to bulk-processor did not start");
                client.newCompleteCommand(job.getKey()).variables(variables).send();
                return;
            }
            Exchange exchange = new DefaultExchange(camelContext);
            // the batch the hand-off created, read as the tenant it was created under (PHEE-486)
            exchange.setProperty(BATCH_ID, destination.get().batchId());
            exchange.setProperty(PAGE_NO, pageNumber);
            exchange.setProperty(PAGE_SIZE, pageSize);
            exchange.setProperty(TENANT_ID, destination.get().tenant());
            exchange.setProperty(TOTAL_TRANSACTION, variables.get(TOTAL_TRANSACTION));
            exchange.setProperty(CURRENT_TRANSACTION_COUNT, currentTransactionCount);
            exchange.setProperty(COMPLETED_TRANSACTION_COUNT, completedTransactionCount);
            exchange.setProperty(FAILED_TRANSACTION_COUNT, failedTransactionCount);
            exchange.setProperty(ONGOING_TRANSACTION_COUNT, ongoingTransactionCount);
            exchange.setProperty(FILE_NAME, variables.get(FILE_NAME));
            exchange.setProperty(REQUEST_ID_STATUS_MAP, variables.getOrDefault(REQUEST_ID_STATUS_MAP, new HashMap<>()));
            exchange.setProperty(REQUEST_ID_ERROR_MAP, variables.getOrDefault(REQUEST_ID_ERROR_MAP, new HashMap<>()));

            sendToCamelRoute(RouteId.BATCH_DETAIL, exchange);

            Boolean reconciliationResult = exchange.getProperty(BATCH_DETAIL_SUCCESS, Boolean.class);
            boolean isReconciliationSuccess = reconciliationResult != null ? reconciliationResult : false;

            if (!isReconciliationSuccess) {
                variables.put(ERROR_CODE, exchange.getProperty(ERROR_CODE));
                variables.put(ERROR_DESCRIPTION, exchange.getProperty(ERROR_DESCRIPTION));
            }
            else{
                exchange.setProperty(FILE_NAME, variables.get(FILE_NAME));
                sendToCamelRoute(RouteId.UPLOAD_RESULT_FILE, exchange);
            }

            variables.put(BATCH_DETAIL_SUCCESS, isReconciliationSuccess);
            variables.put(CURRENT_TRANSACTION_COUNT, exchange.getProperty(CURRENT_TRANSACTION_COUNT));
            variables.put(COMPLETED_TRANSACTION_COUNT, exchange.getProperty(COMPLETED_TRANSACTION_COUNT));
            variables.put(FAILED_TRANSACTION_COUNT, exchange.getProperty(FAILED_TRANSACTION_COUNT));
            variables.put(ONGOING_TRANSACTION_COUNT, exchange.getProperty(ONGOING_TRANSACTION_COUNT));
            variables.put(PAGE_NO, ++pageNumber);
            variables.put(REQUEST_ID_STATUS_MAP, exchange.getProperty(REQUEST_ID_STATUS_MAP));
            variables.put(REQUEST_ID_ERROR_MAP, exchange.getProperty(REQUEST_ID_ERROR_MAP));

            client.newCompleteCommand(job.getKey()).variables(variables).send();
        });

    }
}
