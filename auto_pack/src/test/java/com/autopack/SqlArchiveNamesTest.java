package com.autopack;

import com.autopack.util.SqlArchiveNames;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SqlArchiveNamesTest {
    @Test void formatsOnlyRecognizedIndependentBatches() {
        assertEquals("26_12", SqlArchiveNames.batchSuffix("26年12月独立批次"));
        assertEquals("26_12", SqlArchiveNames.batchSuffix("26年12月独立"));
        assertEquals("27_1", SqlArchiveNames.batchSuffix("27年1月独立批次"));
        assertEquals("27_1", SqlArchiveNames.batchSuffix(" 27年01月独立 "));
        for (String batch : new String[]{"2611", "2612全量", "26年12月全量", "26年13月独立", "26年0月独立", "2026年12月独立"})
            assertEquals(batch, SqlArchiveNames.batchSuffix(batch));
        assertEquals("26_12_独立", SqlArchiveNames.batchSuffix("26/12:独立"));
    }
}
