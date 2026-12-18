package org.mifos.connector.phee.camel.routes;

import org.mifos.connector.phee.utils.LocalFiles;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.mifos.connector.phee.config.OperationsAppProperties;
import org.mifos.connector.phee.config.HandOffTargets;
import org.mifos.connector.phee.config.OperationsAppTokens;
import org.mifos.connector.phee.schema.BatchDetailResponse;
import org.mifos.connector.phee.schema.Transaction;
import org.mifos.connector.phee.schema.TransactionResult;
import org.mifos.connector.phee.schema.Transfer;
import org.mifos.connector.phee.schema.TransferStatus;
import org.mifos.connector.phee.utils.Utils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_DETAIL_SUCCESS;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.BATCH_ID;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.COMPLETED_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.CURRENT_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_CODE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ERROR_DESCRIPTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FAILED_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.FILE_NAME;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.LOCAL_FILE_PATH;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.ONGOING_TRANSACTION_COUNT;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.OVERRIDE_HEADER;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.PAGE_NO;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_STATUS_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_ERROR_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.REQUEST_ID_PARTIES_MAP;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.RESULT_FILE;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.RESULT_TRANSACTION_LIST;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TOTAL_TRANSACTION;
import static org.mifos.connector.phee.zeebe.ZeebeVariables.TRANSACTION_LIST;


@Component
public class BatchDetailRoute extends BaseRouteBuilder {

    @Value("${tenant}")
    public String tenant;

    @Autowired
    public OperationsAppProperties operationsAppProperties;

    @Autowired
    public OperationsAppTokens operationsAppTokens;

    @Autowired
    public HandOffTargets handOffTargets;


    @Override
    public void configure() throws Exception {

        from(RouteId.BATCH_DETAIL.getValue())
                .id(RouteId.BATCH_DETAIL.getValue())
                .log("Starting route " + RouteId.BATCH_DETAIL.name())
                .doTry()
                    .to("direct:batch-detail-api-call")
                    .to("direct:batch-detail-response-handler")
                .doCatch(Exception.class)
                    .log(LoggingLevel.ERROR, "Error in batch detail route: ${exception.message}")
                    .process(exchange -> {
                        exchange.setProperty(BATCH_DETAIL_SUCCESS, false);
                        exchange.setProperty(ERROR_DESCRIPTION, exchange.getException().getMessage());
                        exchange.setProperty(ERROR_CODE, "500");
                    })
                .end();

        from("direct:batch-detail-api-call")
                .routeId("direct:batch-detail-api-call")
                .setHeader("CamelHttpMethod", constant("GET"))
                .setHeader("Accept", constant("application/json"))
                .process(exchange -> {
                    String batchId = exchange.getProperty(BATCH_ID, String.class);
                    String pageNo = exchange.getProperty(PAGE_NO, String.class);
                    String pageSize = exchange.getProperty("pageSize", String.class);
                    String tenantId = exchange.getProperty("tenantId", String.class);
                    // the paying bank's operations app, where hand-off.banks says it is (PHEE-486)
                    HandOffTargets.Target target = handOffTargets.of(tenantId);
                    String url = bffDetailUrl(target.batchDetailUrl(), batchId, Integer.parseInt(pageNo), pageSize);
                    exchange.getIn().setHeader(Exchange.HTTP_URI, url);
                    exchange.getIn().setHeader("Platform-TenantId", target.tenant());
                    // the BFF needs a token once rest.authorization.enabled is true
                    exchange.getIn().setHeader("Authorization", "Bearer " + operationsAppTokens.accessToken(target));
                    logger.info("Calling operations-app batch detail: {} tenant: {}", url, tenantId);
                })
                .toD("${header.CamelHttpUri}")
                // the page lists payers, payees and amounts: only its status is logged (PHEE-562)
                .log("operations-app batch detail answered HTTP ${header.CamelHttpResponseCode}")
                .setProperty("apiResponse", body());


        from("direct:batch-detail-response-handler")
                .id("direct:batch-detail-response-handler")
                .log("Starting route direct:batch-detail-response-handler")
                .choice()
                .when(header("CamelHttpResponseCode").isEqualTo("200"))
                .log(LoggingLevel.INFO, "Batch detail request successful")
                .process(exchange -> {
                    String apiResponse = exchange.getProperty("apiResponse", String.class);
                    BatchDetailResponse batchDetailResponse = objectMapper.readValue(apiResponse, BatchDetailResponse.class);
                    // the page lists payers, payees and amounts: it was logged whole at INFO (PHEE-562)
                    logger.debug("batch detail page {}: {} transfers", exchange.getProperty(PAGE_NO),
                            batchDetailResponse.getContent() == null ? 0 : batchDetailResponse.getContent().size());

                    int pageNo = Integer.parseInt(exchange.getProperty(PAGE_NO, String.class));
                    int currentTransferCount = exchange.getProperty(CURRENT_TRANSACTION_COUNT)!=null ?
                            Integer.parseInt(exchange.getProperty(CURRENT_TRANSACTION_COUNT, String.class)) : 0;
                    int completedTransferCount = exchange.getProperty(COMPLETED_TRANSACTION_COUNT)!=null ?
                            Integer.parseInt(exchange.getProperty(COMPLETED_TRANSACTION_COUNT, String.class)) : 0;
                    int failedTransferCount = exchange.getProperty(FAILED_TRANSACTION_COUNT)!=null ?
                            Integer.parseInt(exchange.getProperty(FAILED_TRANSACTION_COUNT, String.class)) : 0;
                    int ongoingTransferCount = exchange.getProperty(ONGOING_TRANSACTION_COUNT)!=null ?
                            Integer.parseInt(exchange.getProperty(ONGOING_TRANSACTION_COUNT, String.class)) : 0;
                    int totalTransferCount = exchange.getProperty(TOTAL_TRANSACTION)!=null ?
                            Integer.parseInt(exchange.getProperty(TOTAL_TRANSACTION, String.class)) : 0;

                    List<Transfer> transfers = batchDetailResponse.getContent();
                    int completedTransferCountPerPage = 0;
                    int ongoingTransferCountPerPage = 0;
                    int failedTransferCountPerPage = 0;
                    int transferCountPerPage = 0;

                    Map<String, String> requestIdStatusMap;
                    if(exchange.getProperty(REQUEST_ID_STATUS_MAP)!=null){
                        requestIdStatusMap = (Map<String, String>) exchange.getProperty(REQUEST_ID_STATUS_MAP);
                    }
                    else{
                        requestIdStatusMap = new HashMap<>();
                    }

                    Map<String, String> requestIdErrorMap = exchange.getProperty(REQUEST_ID_ERROR_MAP) != null
                            ? (Map<String, String>) exchange.getProperty(REQUEST_ID_ERROR_MAP)
                            : new HashMap<>();

                    Map<String, Map<String, String>> requestIdPartiesMap = exchange.getProperty(REQUEST_ID_PARTIES_MAP) != null
                            ? (Map<String, Map<String, String>>) exchange.getProperty(REQUEST_ID_PARTIES_MAP)
                            : new HashMap<>();

                    for(Transfer transfer : transfers){
                        TransferStatus transferStatus = transfer.getStatus();
                        // by the row's request ID, which the result file looks rows up by: it was the paying bank's
                        // transaction ID, so no row ever found its status (PHEE-486)
                        String requestId = requestIdOf(transfer);
                        requestIdStatusMap.put(requestId, transferStatus.toString());
                        if (TransferStatus.FAILED.equals(transferStatus) && transfer.getErrorInformation() != null) {
                            requestIdErrorMap.put(requestId, transfer.getErrorInformation());
                        } else {
                            requestIdErrorMap.remove(requestId); // a reason belongs to a failure only
                        }
                        requestIdPartiesMap.put(requestId, partiesOf(transfer));

                        if(TransferStatus.COMPLETED.equals(transferStatus)){
                            completedTransferCountPerPage++;
                        }
                        else if(TransferStatus.FAILED.equals(transferStatus)){
                            failedTransferCountPerPage++;
                        }
                        else if(TransferStatus.IN_PROGRESS.equals(transferStatus)){
                            ongoingTransferCountPerPage++;
                        }
                        transferCountPerPage++;
                    }

                    currentTransferCount += transferCountPerPage;
                    completedTransferCount += completedTransferCountPerPage;
                    failedTransferCount += failedTransferCountPerPage;
                    ongoingTransferCount += ongoingTransferCountPerPage;

                    exchange.setProperty(CURRENT_TRANSACTION_COUNT, currentTransferCount);
                    exchange.setProperty(COMPLETED_TRANSACTION_COUNT, completedTransferCount);
                    exchange.setProperty(FAILED_TRANSACTION_COUNT, failedTransferCount);
                    exchange.setProperty(ONGOING_TRANSACTION_COUNT, ongoingTransferCount);
                    exchange.setProperty(REQUEST_ID_STATUS_MAP, requestIdStatusMap);
                    exchange.setProperty(REQUEST_ID_ERROR_MAP, requestIdErrorMap);
                    exchange.setProperty(REQUEST_ID_PARTIES_MAP, requestIdPartiesMap);

                    if(currentTransferCount<=totalTransferCount){
                        exchange.setProperty(BATCH_DETAIL_SUCCESS, true);
                    }
                    else {
                        exchange.setProperty(BATCH_DETAIL_SUCCESS, false);
                    }

                })
                .otherwise()
                .log(LoggingLevel.ERROR, "Batch detail request unsuccessful")
                .process(exchange -> {
                    exchange.setProperty(BATCH_DETAIL_SUCCESS, false);
                    exchange.setProperty(ERROR_DESCRIPTION, exchange.getIn().getBody(String.class));
                    exchange.setProperty(ERROR_CODE, exchange.getIn().getHeader(Exchange.HTTP_RESPONSE_CODE));
                });

        from("direct:upload-result-file")
                .id("direct:upload-result-file")
                .log("Starting route direct:upload-result-file")
                .choice()
                .when(exchange -> exchange.getProperty(BATCH_DETAIL_SUCCESS, Boolean.class))
                .to("direct:download-file")
                .to("direct:get-transaction-array")
                .process(exchange -> {
                    String serverFileName = exchange.getProperty(FILE_NAME, String.class);
                    String batchId = exchange.getProperty(BATCH_ID, String.class);
                    String resultFile = String.format("Result_%s", serverFileName);
                    List<Transaction> transactionList = exchange.getProperty(TRANSACTION_LIST, List.class);
                    // the downloaded batch file has been read: it holds payers and payees, so it isn't left on disk
                    // (PHEE-562); the result file is deleted after its upload (direct:delete-local-file)
                    String downloaded = exchange.getProperty(LOCAL_FILE_PATH, String.class);
                    LocalFiles.delete(downloaded == null ? null : java.nio.file.Paths.get(downloaded));
                    Object property = exchange.getProperty(REQUEST_ID_STATUS_MAP);
                    Map<String, String> requestIdStatusMap = (Map<String, String>) property;
                    Map<String, String> requestIdErrorMap = exchange.getProperty(REQUEST_ID_ERROR_MAP) == null ? Map.of()
                            : (Map<String, String>) exchange.getProperty(REQUEST_ID_ERROR_MAP);
                    List<TransactionResult> transactionResultList = fetchTransactionResult(transactionList, requestIdStatusMap, requestIdErrorMap);
                    exchange.setProperty(RESULT_TRANSACTION_LIST, transactionResultList);
                    exchange.setProperty(RESULT_FILE, resultFile);
                    exchange.setProperty(LOCAL_FILE_PATH, exchange.getProperty(RESULT_FILE));
                    exchange.setProperty(OVERRIDE_HEADER, constant(true));
                })
                .to("direct:update-result-file")
                .to("direct:upload-file");
    }

    /**
     * The Operations app's batch-detail URL for one page. The worker counts pages from 1, as mock-payment-schema did;
     * the bff counts them from 0, so page 1 was its second page and a batch's first transfers were never read
     * (PHEE-486).
     */
    static String bffDetailUrl(String batchDetailUrl, String batchId, int workerPage, String pageSize) {
        return UriComponentsBuilder.fromHttpUrl(batchDetailUrl).queryParam("batchId", batchId).queryParam("pageNo", Math.max(workerPage - 1, 0))
                .queryParam("pageSize", pageSize).toUriString();
    }

    /**
     * The row a paying bank's transfer pays: its client correlation ID, which bulk-processor sets to the row's request
     * ID (X-CorrelationID to channel); its transaction ID only when it has none.
     */
    static String requestIdOf(Transfer transfer) {
        String correlationId = transfer.getClientCorrelationId();
        return correlationId == null || correlationId.isBlank() ? transfer.getTransactionId() : correlationId;
    }

    /**
     * Who the paying bank's transfer debited and credited: its payer and payee DFSPs, party IDs and their types; a field
     * it hasn't is left out. For a CLOSEDLOOP row, both DFSPs are the paying bank and the payer is the programme's
     * account there; the programme bank recorded the row as its own payment to the payee's bank (PHEE-486).
     */
    static Map<String, String> partiesOf(Transfer transfer) {
        Map<String, String> parties = new java.util.LinkedHashMap<>();
        putIfSet(parties, "payerDfspId", transfer.getPayerDfspId());
        putIfSet(parties, "payerPartyId", transfer.getPayerPartyId());
        putIfSet(parties, "payerPartyIdType", transfer.getPayerPartyIdType());
        putIfSet(parties, "payeeDfspId", transfer.getPayeeDfspId());
        putIfSet(parties, "payeePartyId", transfer.getPayeePartyId());
        putIfSet(parties, "payeePartyIdType", transfer.getPayeePartyIdType());
        return parties;
    }

    private static void putIfSet(Map<String, String> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }

    /** Each row with the paying bank's status, and a failed row's reason (PHEE-486). */
    static List<TransactionResult> fetchTransactionResult(List<Transaction> transactionList, Map<String, String> requestIdStatusMap,
            Map<String, String> requestIdErrorMap) {
        List<TransactionResult> transactionResultList = new ArrayList<>();
        for (Transaction transaction : transactionList) {
            TransactionResult transactionResult = Utils.mapToResultDTO(transaction);
            transactionResult.setBatchId(transaction.getBatchId());
            String status = requestIdStatusMap.get(transaction.getRequestId());
            transactionResult.setStatus(status);
            String error = requestIdErrorMap.get(transaction.getRequestId());
            if (error != null) {
                transactionResult.setErrorDescription(error);
            }
            transactionResultList.add(transactionResult);
        }
        return transactionResultList;
    }
}
