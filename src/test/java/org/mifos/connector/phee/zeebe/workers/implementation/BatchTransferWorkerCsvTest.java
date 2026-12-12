package org.mifos.connector.phee.zeebe.workers.implementation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.dataformat.csv.CsvMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mifos.connector.phee.schema.Transaction;

/**
 * PHEE-507: the sub-batch CSV was split on commas by position. bulk-processor writes it with Jackson: values
 * quoted, its own column order, extra columns.
 */
class BatchTransferWorkerCsvTest {

    // a sub-batch file as bulk-processor writes it (after ordering rewrote the batch)
    private static final String BULK_PROCESSOR_CSV = """
            id,request_id,payment_mode,payer_identifier_type,payer_identifier,payee_identifier_type,payee_identifier,amount,currency,note,account_number,batch_id,cycle,payee_dfsp_id,program_shortcode
            0,"44fef1b2-5251-4d10-9f47-a309866f9f5d",CLOSEDLOOP,MSISDN,0413356886,MSISDN,0495822412,10,USD,"Payment to Amelia, with a comma",,"7b990c94-92be-443f-97b0-a1f2c3ecca56",,bluebank,
            1,"d3466fba-143a-4252-a772-a4e1a0a72180",CLOSEDLOOP,MSISDN,0413356886,MSISDN,0495822412,16.50,USD,Payment to Amelia,,"7b990c94-92be-443f-97b0-a1f2c3ecca56",,bluebank,
            """;

    @Test
    void aBulkProcessorFileIsReadByItsHeader() throws Exception {
        List<Transaction> rows = BatchTransferWorker.parseCsv(new CsvMapper(), BULK_PROCESSOR_CSV);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getRequestId()).isEqualTo("44fef1b2-5251-4d10-9f47-a309866f9f5d");
        assertThat(rows.get(0).getNote()).isEqualTo("Payment to Amelia, with a comma");
        assertThat(rows.get(0).getPayeeIdentifier()).isEqualTo("0495822412");
        assertThat(rows.get(1).getAmount()).isEqualTo("16.50");
        assertThat(rows.get(1).getCurrency()).isEqualTo("USD");
    }

    @Test
    void theOriginalTenColumnFormatStillWorks() throws Exception {
        List<Transaction> rows = BatchTransferWorker.parseCsv(new CsvMapper(), """
                id,request_id,payment_mode,payer_identifier_type,payer_identifier,payee_identifier_type,payee_identifier,amount,currency,note
                0,abc,CLOSEDLOOP,MSISDN,1,MSISDN,2,10,USD,note
                """);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getRequestId()).isEqualTo("abc");
            assertThat(row.getNote()).isEqualTo("note");
        });
    }

    @Test
    void theHandOffFileHasTheIntakeColumnsOnly_andTheRowsUnchanged() throws Exception {
        CsvMapper csvMapper = new CsvMapper();
        List<Transaction> rows = BatchTransferWorker.parseCsv(csvMapper, BULK_PROCESSOR_CSV);

        String handOff = BatchTransferWorker.handOffCsv(csvMapper, rows);

        String[] lines = handOff.split("\n");
        assertThat(lines[0]).isEqualTo(String.join(",", BatchTransferWorker.INTAKE_COLUMNS));
        assertThat(lines).hasSize(3);
        List<Transaction> back = BatchTransferWorker.parseCsv(csvMapper, handOff);
        assertThat(back.get(0).getPaymentMode()).isEqualTo("CLOSEDLOOP");
        assertThat(back.get(0).getNote()).isEqualTo("Payment to Amelia, with a comma");
        assertThat(back.get(0).getRequestId()).isEqualTo("44fef1b2-5251-4d10-9f47-a309866f9f5d");
        assertThat(back.get(1).getAmount()).isEqualTo("16.50");
        assertThat(back.get(1).getBatchId()).isNull();
    }
}
