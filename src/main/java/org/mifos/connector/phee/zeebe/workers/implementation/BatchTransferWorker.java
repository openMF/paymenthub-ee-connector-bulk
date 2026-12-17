package org.mifos.connector.phee.zeebe.workers.implementation;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SequenceWriter;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.dataformat.csv.CsvMapper;
import com.fasterxml.jackson.dataformat.csv.CsvSchema;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.mifos.connector.common.util.JsonWebSignature;
import org.mifos.connector.phee.config.HandOffTargets;
import org.mifos.connector.phee.config.PaymentModeConfiguration;
import org.mifos.connector.phee.config.PaymentModeMapping;
import org.mifos.connector.phee.file.FileTransferService;
import org.mifos.connector.phee.schema.Transaction;
import org.mifos.connector.phee.schema.TransactionResult;
import org.mifos.connector.phee.utils.Utils;
import org.mifos.connector.phee.zeebe.workers.BaseWorker;
import org.springframework.core.io.FileSystemResource;
import org.mifos.connector.phee.utils.LocalFiles;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.ObjectUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import javax.crypto.BadPaddingException;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.spec.InvalidKeySpecException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mifos.connector.phee.zeebe.ZeebeVariables.*;
import static org.mifos.connector.phee.zeebe.workers.Worker.INIT_BATCH_TRANSFER;


@Component
public class BatchTransferWorker extends BaseWorker {

    /**
     * The programme batch a crediting batch was split from, sent with the hand-off (PHEE-486). The paying tenant's
     * bulk-processor knows by it that the batch was handed to it to pay, so it pays the rows itself (on-us) instead of
     * handing them off again.
     */
    static final String PROGRAM_BATCH_ID_HEADER = "X-Program-Batch-ID";

    /** The programme the crediting batch pays, so the paying bank pays from its account there (PHEE-486). */
    static final String PROGRAM_ID_HEADER = "X-Program-ID";

    /**
     * The registering institution that owns the programme (PHEE-486). Not {@code X-Registering-Institution-ID}, which
     * would run the paying bank's GovStack flow.
     */
    static final String PROGRAM_INSTITUTION_ID_HEADER = "X-Program-Institution-ID";

    /** bulk-processor's variables for the programme batch's programme and its registering institution. */
    static final String PROGRAM_ID_VARIABLE = "programId";
    static final String REGISTERING_INSTITUTE_ID_VARIABLE = "registeringInstituteId";

    /** What the hand-off tells the paying bank about the programme (PHEE-486); any of them may be null. */
    record Programme(String batchId, String programId, String institutionId) {

        static Programme from(Map<String, Object> variables) {
            return new Programme(text(variables.get(BATCH_ID)), text(variables.get(PROGRAM_ID_VARIABLE)),
                    text(variables.get(REGISTERING_INSTITUTE_ID_VARIABLE)));
        }

        private static String text(Object value) {
            return value == null || value.toString().isBlank() ? null : value.toString();
        }

        void addTo(HttpHeaders headers) {
            if (batchId != null) {
                headers.set(PROGRAM_BATCH_ID_HEADER, batchId);
            }
            // both or neither: the paying bank looks the programme up by the two together
            if (programId != null && institutionId != null) {
                headers.set(PROGRAM_ID_HEADER, programId);
                headers.set(PROGRAM_INSTITUTION_ID_HEADER, institutionId);
            }
        }
    }

    /** The columns bulk-processor's intake accepts (its {@code csv.columnNames}), in its order. */
    static final List<String> INTAKE_COLUMNS = List.of("id", "request_id", "payment_mode", "payer_identifier_type",
            "payer_identifier", "payee_identifier_type", "payee_identifier", "amount", "currency", "note");

    @Autowired
    @Qualifier("awsStorage")
    private FileTransferService fileTransferService;

    @Value("${application.bucket-name}")
    private String bucketName;

    @Value("${config.completion-threshold-check.wait-timer}")
    private String waitTimer;


    @Autowired
    private HandOffTargets handOffTargets;

    /** For this Payment Hub's own bulk-processor, whose certificate is self-signed on a local deployment. */
    @Autowired
    @Qualifier("trustAllRestTemplate")
    private RestTemplate restTemplate;

    /**
     * For a bank's bulk-processor on another Payment Hub (hand-off.banks): its certificate is checked, as the batch file
     * of payees and amounts goes to it (PHEE-486).
     */
    @Autowired
    @Qualifier("restTemplate")
    private RestTemplate verifyingRestTemplate;

    @Value("${json_web_signature.privateKey}")
    private String privateKeyString;

    @Autowired
    private PaymentModeConfiguration paymentModeConfiguration;

    @Value("${tenant}")
    public String tenant;

    @Override
    public void setup() {
        logger.info("## generating " + INIT_BATCH_TRANSFER + "zeebe worker");
        newWorker(INIT_BATCH_TRANSFER, (client, job) ->{
            Map<String, Object> variables = job.getVariablesAsMap();
            String debulkingDfspId = requiredVariable(variables, DEBULKINGDFSPID);
            String payeeDfspId = variables.get(PAYEE_DFSP_ID) != null ? variables.get(PAYEE_DFSP_ID).toString() : null;
            variables.put("waitTimer", waitTimer);

            String paymentMode = (String) variables.get(PAYMENT_MODE);
            String fileName = (String) variables.get(FILE_NAME);

            byte[] bytes = fileTransferService.downloadFileAsStream((String) variables.get(FILE_NAME), bucketName);
            String csvData = new String(bytes, StandardCharsets.UTF_8);
            List<Transaction> transactionList = parseCsv(csvMapper, csvData);
            String rootDirectory = System.getProperty("user.dir");

            // Create the file path using the root directory and file name
            String filePath = rootDirectory + File.separator + fileName;

            if(!isPaymentModeValid(paymentMode)){
                String serverFileName = (String) variables.get(FILE_NAME);
                String resultFile = String.format("Result_%s", serverFileName);
                uploadResultFileWithError(transactionList, resultFile);
                variables.put(INIT_BATCH_TRANSFER_SUCCESS, false);
            }
            else{
                // the intake's columns only, rows unchanged: a sub-batch file has bulk-processor's 15 columns, which
                // its intake refuses as "Invalid file structure", and the rows stay CLOSEDLOOP so the paying bank pays
                // them on-us; they were rewritten to mojaloop (PHEE-486)
                String handOffCsv = handOffCsv(csvMapper, transactionList);
                writeCsvToFile(handOffCsv, filePath);
                Programme programme = Programme.from(variables);
                String clientCorrelationId = handOffCorrelationId(programme.batchId(), fileName);
                // the hand-off file is the batch's payees and amounts: deleted once sent (PHEE-562)
                String batchId = LocalFiles.deletingAfter(Paths.get(filePath), () -> invokeBatchTransactionApi(fileName, handOffCsv, filePath,
                        clientCorrelationId, debulkingDfspId, payeeDfspId, programme));
                logger.info("invokeBatchTransactionApi: {}", batchId);
                if(!ObjectUtils.isEmpty(batchId)){
                    variables.put(INIT_BATCH_TRANSFER_SUCCESS, true);
                    // the batch summary and detail are read for the batch this hand-off created (PHEE-486)
                    variables.put(DESTINATION_BATCH_ID, batchId);
                    variables.put(DESTINATION_TENANT, debulkingDfspId);
                    logger.info("Source batchId: {}", variables.get(BATCH_ID));
                    logger.info("Destination batchId: {}", batchId);
                }
            }
            // joined: a completion that was lost left the job to time out and run again (PHEE-486)
            client.newCompleteCommand(job.getKey()).variables(variables).send().join();
        });

    }

    /**
     * The hand-off's {@code X-CorrelationID}: the same for every attempt at one sub-batch, so the paying bank answers a
     * retried hand-off with the crediting batch the first attempt started. It was random for each attempt, and every
     * retry started another crediting batch with the same rows (PHEE-486). Random when there is no programme batch.
     */
    static String handOffCorrelationId(String programmeBatchId, String subBatchFile) {
        if (programmeBatchId == null || programmeBatchId.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return UUID.nameUUIDFromBytes(("hand-off|" + programmeBatchId + "|" + subBatchFile).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void writeCsvToFile(String csvData, String filePath) throws IOException {
        Path path = Paths.get(filePath);
        Files.write(path, csvData.getBytes(StandardCharsets.UTF_8));
    }

    private void uploadResultFileWithError(List<Transaction> transactionList, String resultFile) {
        List<TransactionResult> transactionResultList = updateTransactionStatusToFailed(transactionList);

        try {
            csvWriter(transactionResultList, TransactionResult.class, csvMapper, true, resultFile);
            fileTransferService.uploadFile(new File(resultFile), bucketName);
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            LocalFiles.delete(Paths.get(resultFile)); // PHEE-562
        }
    }

    private boolean isPaymentModeValid(String paymentMode) {
        PaymentModeMapping mapping = paymentModeConfiguration.getByMode(paymentMode);
        return mapping != null;
    }
    public String invokeBatchTransactionApi(String filename, String csvData, String filePath, String clientCorrelationId, String tenant, String payeeDfspId,
            Programme programme) throws Exception {
        // the paying bank's bulk-processor, as its tenant there, where hand-off.banks says it is (PHEE-486)
        HandOffTargets.Target target = handOffTargets.of(tenant);
        tenant = target.tenant();
        String signature = generateSignature(clientCorrelationId, tenant, csvData, true, filePath);
        String batchTransactionUrl = target.batchTransactionUrl();
        String url = UriComponentsBuilder.fromHttpUrl(batchTransactionUrl)
                .queryParam("type", "csv").toUriString();

        HttpEntity<MultiValueMap<String, Object>> requestEntity = createHttpEntity(filename, filePath, clientCorrelationId, tenant, payeeDfspId,
                programme, signature);
        return executeBatchTransactionRequest(target.thisHub() ? restTemplate : verifyingRestTemplate, url, requestEntity);
    }



    private HttpEntity<MultiValueMap<String, Object>> createHttpEntity(String filename, String filePath, String clientCorrelationId, String tenant,
            String payeeDfspId, Programme programme, String signature) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set("purpose", "test payment");
        headers.set("filename", filename);
        headers.set("X-CorrelationID", clientCorrelationId);
        headers.set("Platform-TenantId", tenant);
        headers.set("X-SIGNATURE", signature);
        headers.set("Type", "csv");
        if(payeeDfspId != null){
            headers.set("X-PayeeDFSP-ID", payeeDfspId);
        }
        programme.addTo(headers);

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        // a file part: bulk-processor reads multipart "data" as a file (since its Java 21 migration), and a plain text
        // field was refused with 400 "No file was uploaded with the request", so the hand-off never started (PHEE-486)
        body.add("data", new FileSystemResource(filePath));

        return new HttpEntity<>(body, headers);
    }

    private String executeBatchTransactionRequest(RestTemplate client, String url, HttpEntity<MultiValueMap<String, Object>> requestEntity)
            throws JsonProcessingException {
        ResponseEntity<String> response = client.exchange(url, HttpMethod.POST, requestEntity, String.class);

        String batchTransactionResponse = response != null ? response.getBody() : null;
        JsonNode jsonNode = objectMapper.readTree(batchTransactionResponse);
        return jsonNode.get("PollingPath").asText().split("/")[3];
    }

    /**
     * The hand-off file: the rows with the intake's columns only, in its order, written by Jackson so a note with a
     * comma stays one value (PHEE-486).
     */
    static String handOffCsv(CsvMapper csvMapper, List<Transaction> rows) throws IOException {
        CsvSchema.Builder schema = CsvSchema.builder().setUseHeader(true);
        INTAKE_COLUMNS.forEach(schema::addColumn);
        return csvMapper.writer(schema.build()).with(JsonGenerator.Feature.IGNORE_UNKNOWN).writeValueAsString(rows);
    }

    /**
     * The sub-batch's rows, read by the CSV's header. They were split on commas by position: bulk-processor writes its
     * files with Jackson, which quotes values and orders the columns its own way, so each request_id kept its quotes
     * (and channel got them as X-CorrelationID), a note with a comma was cut, and the columns could be the wrong ones
     * (PHEE-507).
     */
    static List<Transaction> parseCsv(CsvMapper csvMapper, String csvData) throws IOException {
        try (MappingIterator<Transaction> rows = csvMapper.readerFor(Transaction.class).with(CsvSchema.emptySchema().withHeader())
                .readValues(csvData)) {
            return new ArrayList<>(rows.readAll());
        }
    }

    private List<TransactionResult> updateTransactionStatusToFailed(List<Transaction> transactionList) {
        List<TransactionResult> transactionResultList = new ArrayList<>();
        for (Transaction transaction : transactionList) {
            TransactionResult transactionResult = Utils.mapToResultDTO(transaction);
            transactionResult.setErrorCode("404");
            transactionResult.setErrorDescription("Payment mode not configured");
            transactionResult.setStatus("Failed");
            transactionResultList.add(transactionResult);
        }
        return transactionResultList;
    }

    private <T> void csvWriter(List<T> data, Class<T> tClass, CsvMapper csvMapper,
                               boolean overrideHeader, String filepath) throws IOException {
        CsvSchema csvSchema = csvMapper.schemaFor(tClass);
        if (overrideHeader) {
            csvSchema = csvSchema.withHeader();
        } else {
            csvSchema = csvSchema.withoutHeader();
        }
        File file = new File(filepath);
        SequenceWriter writer = csvMapper.writerWithSchemaFor(tClass).with(csvSchema).writeValues(file);
        for (T object: data) {
            writer.write(object);
        }
    }
    protected String generateSignature(String clientCorrelationId, String tenant, String filename, boolean isDataAFile, String filePath) throws IOException,
            NoSuchPaddingException, IllegalBlockSizeException, NoSuchAlgorithmException,
            BadPaddingException, InvalidKeySpecException, InvalidKeyException {


        JsonWebSignature jsonWebSignature = new JsonWebSignature.JsonWebSignatureBuilder()
                .setClientCorrelationId(clientCorrelationId)
                .setTenantId(tenant)
                .setIsDataAsFile(isDataAFile)
                .setData(filePath)
                .build();

        return jsonWebSignature.getSignature(privateKeyString);
    }
}
