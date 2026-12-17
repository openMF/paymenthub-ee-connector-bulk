package org.mifos.connector.phee.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local copies of batch files hold payers, payees and amounts. They were left in the working directory after a
 * hand-off or a result upload (PHEE-562): each is deleted once it has been used.
 */
public final class LocalFiles {

    private static final Logger logger = LoggerFactory.getLogger(LocalFiles.class);

    /** Work that uses a local file. */
    @FunctionalInterface
    public interface FileWork<T> {

        T run() throws Exception;
    }

    private LocalFiles() {}

    /** Runs the work, then deletes the file, whether the work succeeded or not. */
    public static <T> T deletingAfter(Path file, FileWork<T> work) throws Exception {
        try {
            return work.run();
        } finally {
            delete(file);
        }
    }

    /** Deletes the file if it's there; a failure is logged (by file name only), not thrown. */
    public static void delete(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            logger.warn("could not delete local file {}: {}", file.getFileName(), e.getClass().getSimpleName());
        }
    }
}
