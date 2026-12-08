package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.mifos.connector.phee.config.OperationsAppProperties;
import org.mifos.connector.phee.config.OperationsAppTokens;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * The failure branch used to read ERROR_CODE and ERROR_DESCRIPTION from an exchange no route ever saw, so it always
 * reported {@code null, null}. The reason now comes from the summary call itself.
 */
class BatchSummaryWorkerTest {

    private static final String URL = "http://bff/api/v1/batch?batchId=B1";

    private BatchSummaryWorker worker;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        worker = new BatchSummaryWorker();
        useBff(worker, "http://bff");
        ReflectionTestUtils.setField(worker, "restTemplate", restTemplate);
    }

    @Test
    void aSummaryIsReturnedWithNoError() {
        server.expect(requestTo(URL)).andExpect(header("Platform-TenantId", "greenbank"))
                .andExpect(header("Authorization", "Bearer token-greenbank"))
                .andRespond(withSuccess("{\"batchId\":\"B1\",\"total\":2,\"successful\":2,\"failed\":0,\"ongoing\":0}",
                        MediaType.APPLICATION_JSON));

        BatchSummaryWorker.SummaryResponse response = worker.callApi("B1", "greenbank");

        assertThat(response.batch().getTotal()).isEqualTo(2L);
        assertThat(response.errorCode()).isNull();
        assertThat(response.errorDescription()).isNull();
        server.verify();
    }

    @Test
    void anHttpErrorIsReportedWithItsStatusAndBody() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND).body("no such batch"));

        BatchSummaryWorker.SummaryResponse response = worker.callApi("B1", "greenbank");

        assertThat(response.batch()).isNull();
        assertThat(response.errorCode()).isEqualTo("404");
        assertThat(response.errorDescription()).contains("404").contains("no such batch");
    }

    @Test
    void aServerErrorIsReportedToo() {
        server.expect(requestTo(URL)).andRespond(withServerError());

        BatchSummaryWorker.SummaryResponse response = worker.callApi("B1", "greenbank");

        assertThat(response.errorCode()).isEqualTo("500");
    }

    @Test
    void aCallThatNeverGetsAnAnswerIsReportedAsFailed() {
        useBff(worker, "http://127.0.0.1:1");
        ReflectionTestUtils.setField(worker, "restTemplate", new RestTemplate());

        BatchSummaryWorker.SummaryResponse response = worker.callApi("B1", "greenbank");

        assertThat(response.batch()).isNull();
        assertThat(response.errorCode()).isEqualTo(BatchSummaryWorker.SUMMARY_CALL_FAILED);
        assertThat(response.errorDescription()).startsWith("Batch summary call failed:");
    }

    /** The summary comes from the Operations app (bff), with the tenant's token (PHEE-486). */
    private static void useBff(BatchSummaryWorker worker, String contactpoint) {
        OperationsAppProperties operationsApp = new OperationsAppProperties(contactpoint, "u", "p",
                new OperationsAppProperties.Endpoints("/oauth/token", "/api/v1/batch", "/api/v1/batch/detail"));
        ReflectionTestUtils.setField(worker, "operationsAppProperties", operationsApp);
        ReflectionTestUtils.setField(worker, "handOffTargets", new org.mifos.connector.phee.config.HandOffTargets(null,
                new org.mifos.connector.phee.config.BulkProcessorProperties("https://bp",
                        new org.mifos.connector.phee.config.BulkProcessorProperties.Endpoints("/batchtransactions")),
                operationsApp));
        OperationsAppTokens tokens = mock(OperationsAppTokens.class);
        when(tokens.accessToken(org.mockito.ArgumentMatchers.any(org.mifos.connector.phee.config.HandOffTargets.Target.class)))
                .thenAnswer(a -> "token-" + a.<org.mifos.connector.phee.config.HandOffTargets.Target>getArgument(0).tenant());
        ReflectionTestUtils.setField(worker, "operationsAppTokens", tokens);
    }
}
