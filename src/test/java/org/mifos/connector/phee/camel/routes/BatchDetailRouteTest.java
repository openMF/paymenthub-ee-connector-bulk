package org.mifos.connector.phee.camel.routes;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mifos.connector.phee.schema.Transaction;
import org.mifos.connector.phee.schema.TransactionResult;
import org.mifos.connector.phee.schema.Transfer;

/** The batch detail is read from the Operations app (bff), whose pages count from 0 (PHEE-486). */
class BatchDetailRouteTest {

    @Test
    void theWorkersFirstPageIsTheBffsPageZero() {
        assertThat(BatchDetailRoute.bffDetailUrl("http://bff/api/v1/batch/detail", "B1", 1, "5"))
                .isEqualTo("http://bff/api/v1/batch/detail?batchId=B1&pageNo=0&pageSize=5");
        assertThat(BatchDetailRoute.bffDetailUrl("http://bff/api/v1/batch/detail", "B1", 3, "5")).contains("pageNo=2");
    }

    @Test
    void aTransferPaysTheRowWhoseRequestIdIsItsClientCorrelationId() {
        Transfer transfer = new Transfer();
        transfer.setTransactionId("bank-txn-1");
        transfer.setClientCorrelationId("req-1");
        assertThat(BatchDetailRoute.requestIdOf(transfer)).isEqualTo("req-1");

        transfer.setClientCorrelationId(null);
        assertThat(BatchDetailRoute.requestIdOf(transfer)).isEqualTo("bank-txn-1");
    }

    @Test
    void eachResultRowCarriesItsStatus_andAFailedRowItsReason() {
        Transaction paid = new Transaction();
        paid.setRequestId("req-1");
        Transaction refused = new Transaction();
        refused.setRequestId("req-2");

        List<TransactionResult> results = BatchDetailRoute.fetchTransactionResult(List.of(paid, refused),
                Map.of("req-1", "COMPLETED", "req-2", "FAILED"), Map.of("req-2", "payee is not a customer"));

        assertThat(results).extracting(TransactionResult::getStatus).containsExactly("COMPLETED", "FAILED");
        assertThat(results).extracting(TransactionResult::getErrorDescription).containsExactly(null, "payee is not a customer");
    }

    @Test
    void theRowsPartiesAreThePayingBanksTransfers() {
        Transfer transfer = new Transfer();
        transfer.setPayerDfspId("redbank");
        transfer.setPayerPartyId("0423810475");
        transfer.setPayerPartyIdType("MSISDN");
        transfer.setPayeeDfspId("redbank");
        transfer.setPayeePartyId("0423810478");

        assertThat(BatchDetailRoute.partiesOf(transfer)).containsExactly(Map.entry("payerDfspId", "redbank"),
                Map.entry("payerPartyId", "0423810475"), Map.entry("payerPartyIdType", "MSISDN"), Map.entry("payeeDfspId", "redbank"),
                Map.entry("payeePartyId", "0423810478"));
    }
}
