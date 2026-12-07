package io.jarvis.c63phonemizer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class FrontendTest {
    private static void require(boolean ok, String test) {
        if (!ok) throw new AssertionError(test);
    }

    public static void main(String[] args) throws Exception {
        Path pinned = Paths.get(args[0]);
        Path rebuilt = Paths.get(args[1]);
        require(Frontend.dataHash(rebuilt).equals(Corpus.DATA_SHA), "rebuilt_data_tree");
        String reference = Frontend.check(pinned);
        require(reference.contains("\"pass\":true") && reference.contains("\"matched\":31")
                && reference.contains("\"mismatch\":[]"), "all_reference_sequences");
        System.out.println(reference);
        require(Frontend.check(rebuilt).equals(reference), "reinitialize_with_rebuilt_tree");

        int first = Corpus.IDS[0][0][0];
        try {
            Corpus.IDS[0][0][0] = -1;
            String mismatch = Frontend.check(pinned);
            require(mismatch.contains("\"pass\":false") && mismatch.contains("\"matched\":30")
                    && mismatch.contains("\"phrase\":1,\"sentence\":1,\"first_diff\":0")
                    && mismatch.contains("\"expected_id\":-1,\"actual_id\":" + first), "numeric_mismatch");
        } finally {
            Corpus.IDS[0][0][0] = first;
        }

        Path added = Files.createFile(pinned.resolve("unexpected-data-file"));
        try {
            Frontend.check(pinned);
            throw new AssertionError("changed_data_accepted");
        } catch (IOException error) {
            require(error.getMessage().equals("data_hash_mismatch"), "changed_data_rejected");
        } finally {
            Files.delete(added);
        }
        require(Frontend.check(pinned).equals(reference), "reinitialize_after_failed_checks");
        System.out.println("{\"rebuilt_data_tree\":true,\"repeat\":true,\"numeric_mismatch\":true,\"corrupt_data_rejected\":true}");
    }
}
