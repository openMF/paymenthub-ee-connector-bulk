package org.mifos.connector.phee.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PHEE-562: a local batch file (payers, payees, amounts) is deleted once used, whether the work succeeded or not. */
class LocalFilesTest {

    @TempDir
    Path dir;

    @Test
    void theFileIsDeletedAfterWorkThatSucceeds() throws Exception {
        Path file = Files.writeString(dir.resolve("hand-off.csv"), "payee,amount");

        assertEquals("batch-1", LocalFiles.deletingAfter(file, () -> "batch-1"));

        assertFalse(Files.exists(file));
    }

    @Test
    void theFileIsDeletedAfterWorkThatFails() throws IOException {
        Path file = Files.writeString(dir.resolve("hand-off.csv"), "payee,amount");

        assertThrows(IllegalStateException.class, () -> LocalFiles.deletingAfter(file, () -> {
            throw new IllegalStateException("the paying bank refused it");
        }));

        assertFalse(Files.exists(file));
    }

    @Test
    void aMissingFileOrNoFileIsFine() {
        LocalFiles.delete(dir.resolve("never-written.csv"));
        LocalFiles.delete(null);
    }
}
