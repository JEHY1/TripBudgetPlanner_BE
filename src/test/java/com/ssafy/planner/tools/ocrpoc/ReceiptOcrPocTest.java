package com.ssafy.planner.tools.ocrpoc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 외부 호출 없는 local 제공자로 실행 도구의 입출력 경로만 확인한다. */
class ReceiptOcrPocTest {
    @TempDir
    Path temp;

    @Test
    void writesSummaryAndResultsOutsideRepository() throws Exception {
        Path images = Files.createDirectories(temp.resolve("images"));
        Files.write(images.resolve("r01.jpg"), new byte[] {(byte) 0xFF, (byte) 0xD8});
        Path truth = temp.resolve("truth.csv");
        Files.writeString(truth, "file,total_amount,transaction_date,merchant_name\n"
                + "r01.jpg,15500,2026-12-17,예시커피\nmissing.jpg,1,,\n", StandardCharsets.UTF_8);
        Path workingDir = Files.createDirectories(temp.resolve("repo"));
        Files.createDirectories(workingDir.resolve(".git"));

        Path out = ReceiptOcrPoc.run(Map.of(
                "images", images.toString(),
                "truth", truth.toString(),
                "out", temp.resolve("out").toString(),
                "providers", "local"), name -> null, workingDir);

        String summary = Files.readString(out.resolve("summary.md"));
        assertTrue(summary.contains("| local-noop | 1 | 1 | 0/1 (0%)"), summary);
        String results = Files.readString(out.resolve("results.csv"), StandardCharsets.UTF_8);
        assertEquals(2, results.lines().count(), "헤더 + 이미지가 있는 1행");
        assertTrue(results.contains("r01.jpg,local-noop,OK"), results);
    }

    @Test
    void refusesOutputInsideRepositoryAndMissingKeys() throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.createDirectories(repo.resolve(".git"));
        Path images = Files.createDirectories(temp.resolve("images"));
        Path truth = temp.resolve("truth.csv");
        Files.writeString(truth, "file,total_amount,transaction_date,merchant_name\n");

        assertThrows(IllegalArgumentException.class, () -> ReceiptOcrPoc.run(Map.of(
                "images", images.toString(), "truth", truth.toString(),
                "out", repo.resolve("poc-out").toString(), "providers", "local"), name -> null, repo));
        assertThrows(IllegalStateException.class, () -> ReceiptOcrPoc.run(Map.of(
                "images", images.toString(), "truth", truth.toString(),
                "out", temp.resolve("out").toString()), name -> null, repo));
    }

    @Test
    void parsesArgumentsAndMimeTypes() {
        assertEquals(Map.of("images", "a", "help", "true"), ReceiptOcrPoc.parseArgs(new String[] {"--images", "a", "--help"}));
        assertThrows(IllegalArgumentException.class, () -> ReceiptOcrPoc.parseArgs(new String[] {"--images"}));
        assertEquals("image/jpeg", ReceiptOcrPoc.mimeType(Path.of("A.JPEG")));
        assertEquals("image/webp", ReceiptOcrPoc.mimeType(Path.of("a.webp")));
    }
}
