package org.mifos.connector.phee.camel.routes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.Exchange;
import org.apache.camel.builder.AdviceWith;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mifos.connector.phee.config.HandOffTargets;
import org.mifos.connector.phee.config.OperationsAppTokens;
import org.slf4j.LoggerFactory;

/**
 * PHEE-562: a bff batch detail page lists payers, payees and amounts. The route that fetches it logged it whole at
 * INFO; it now logs only the answer's status.
 */
class BatchDetailRouteLoggingTest {

    private static final String PAGE = """
            {"content":[{"transactionId":"t-1","payerPartyId":"0413356886","payeePartyId":"0495822412","amount":7}],
             "totalElements":1}""";

    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void listen() {
        logged.start();
        root.addAppender(logged);
    }

    @AfterEach
    void stopListening() {
        root.detachAppender(logged);
    }

    @Test
    void aDetailPageIsNotLoggedAtInfo() throws Exception {
        BatchDetailRoute route = new BatchDetailRoute();
        route.objectMapper = new ObjectMapper();
        route.handOffTargets = mock(HandOffTargets.class);
        route.operationsAppTokens = mock(OperationsAppTokens.class);
        HandOffTargets.Target redbank = new HandOffTargets.Target("redbank", "redbank", "http://bulk/batchtransactions",
                "http://bff/api/v1/batch", "http://bff/api/v1/batch/detail", "http://bff/oauth/token", "u", "p", true);
        when(route.handOffTargets.of("redbank")).thenReturn(redbank);
        when(route.operationsAppTokens.accessToken(redbank)).thenReturn("token");

        try (DefaultCamelContext camel = new DefaultCamelContext()) {
            camel.addRoutes(route);
            // the bff's answer, in place of the HTTP call
            AdviceWith.adviceWith(camel, "direct:batch-detail-api-call", a -> a.weaveByToString(".*CamelHttpUri.*").replace()
                    .setHeader(Exchange.HTTP_RESPONSE_CODE, a.constant(200)).setBody(a.constant(PAGE)));
            camel.start();

            logged.list.clear(); // AdviceWith logs the advised route, test page included
            Exchange exchange = new DefaultExchange(camel);
            exchange.setProperty("batchId", "b-1");
            exchange.setProperty("pageNo", "1");
            exchange.setProperty("pageSize", "20");
            exchange.setProperty("tenantId", "redbank");
            Exchange done = camel.createProducerTemplate().send("direct:batch-detail-api-call", exchange);

            assertThat(done.getException()).isNull();
            assertThat(done.getProperty("apiResponse", String.class)).isEqualTo(PAGE);
        }

        assertThat(logged.list).filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
                .extracting(ILoggingEvent::getFormattedMessage)
                .noneSatisfy(m -> assertThat(m).containsAnyOf("0413356886", "0495822412", "payeePartyId", "\"content\""))
                .anySatisfy(m -> assertThat(m).contains("operations-app batch detail answered HTTP 200"));
    }
}
