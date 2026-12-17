package com.ssafy.planner.tools.ocrpoc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.external.ReceiptOcrClient.OcrResult;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.Attempt;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.FieldStats;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.Match;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.ProviderSummary;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.Truth;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.UnitPrice;

import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OcrPocReportTest {
    private static final Truth CAFE = new Truth("r01.jpg", 15_500L, LocalDate.of(2026, 12, 17), "예시커피 강남점");

    @Test
    void readsTruthCsvWithBomQuotesCommentsAndBlanks() throws Exception {
        String csv = "\uFEFFfile,total_amount,transaction_date,merchant_name\n"
                + "# 주석 줄\n"
                + "r01.jpg,\"15,500\",2026-12-17,예시커피 강남점\n"
                + "r02.png,12300원,,\"(주)예시마트, 역삼\"\n";

        List<Truth> truths = OcrPocReport.readTruth(new StringReader(csv));

        assertEquals(List.of(
                CAFE,
                new Truth("r02.png", 12_300L, null, "(주)예시마트, 역삼")), truths);
    }

    @Test
    void rejectsMissingHeaderAndBadDate() {
        assertThrows(IllegalArgumentException.class,
                () -> OcrPocReport.readTruth(new StringReader("file,total\nr.jpg,1\n")));
        assertThrows(IllegalArgumentException.class, () -> OcrPocReport.readTruth(new StringReader(
                "file,total_amount,transaction_date,merchant_name\nr.jpg,1,2026/12/17,x\n")));
    }

    @Test
    void merchantMatchIgnoresCorporateMarksSpacingAndWidth() {
        assertEquals(Match.CORRECT, OcrPocReport.match("merchantName",
                new Truth("f", null, null, "(주)예시마트"), result("주식회사 예시 마트", null, null, Map.of())));
        assertEquals(Match.WRONG, OcrPocReport.match("merchantName", CAFE, result("예시커피", null, null, Map.of())));
        assertTrue(OcrPocReport.merchantPartialMatch(CAFE, result("예시커피", null, null, Map.of())));
        assertEquals(Match.MISSING, OcrPocReport.match("totalAmount", CAFE, null));
        assertEquals(Match.NO_TRUTH, OcrPocReport.match("transactionDate",
                new Truth("f", 1L, null, null), result(null, LocalDate.now(), 1L, Map.of())));
    }

    @Test
    void summarizesAccuracyConfidenceLatencyAndCalls() {
        List<Attempt> attempts = List.of(
                new Attempt("p", CAFE, result("예시커피 강남점", LocalDate.of(2026, 12, 17), 15_500L,
                        Map.of("merchantName", 0.97, "transactionDate", 0.92, "totalAmount", 0.99)), null, 100, true),
                new Attempt("p", CAFE, result("예시커피", LocalDate.of(2026, 12, 18), 15_500L,
                        Map.of("merchantName", 0.6, "totalAmount", 0.85)), null, 300, true),
                new Attempt("p", CAFE, null, "OCR_TIMEOUT", 900, true),
                new Attempt("other", CAFE, null, "OCR_UNSUPPORTED_IMAGE", 1, false));

        ProviderSummary summary = OcrPocReport.summarize("p", attempts);

        assertEquals(3, summary.images());
        assertEquals(2, summary.succeeded());
        assertEquals(Map.of("OCR_TIMEOUT", 1), summary.errors());
        assertEquals(3, summary.billableCalls());
        assertEquals(300, summary.p50Millis());
        assertEquals(900, summary.p90Millis());
        assertEquals(433, summary.meanMillis());

        FieldStats total = summary.fields().get("totalAmount");
        assertEquals(3, total.withTruth());
        assertEquals(2, total.correct());
        assertEquals(1, total.missing());
        assertEquals(List.of(0, 0, 1, 0, 1), toList(total.bucketCounts()));
        assertEquals(1, total.highCorrect());
        assertEquals(1, total.lowCorrect());

        FieldStats date = summary.fields().get("transactionDate");
        assertEquals(1, date.correct());
        assertEquals(1, date.wrong());
        assertEquals(1, date.noConfidence(), "두 번째 시도의 날짜는 신뢰도 없이 나왔다");
        assertEquals(1, date.lowTotal());
        assertEquals(0, date.lowCorrect());

        assertEquals(1, summary.fields().get("merchantName").correct());
        assertEquals(2, summary.merchantPartial());

        String markdown = OcrPocReport.markdown(List.of(summary),
                Map.of("p", new UnitPrice("USD", new BigDecimal("0.01"))));
        assertTrue(markdown.contains("| p | 3 | 2 | 2/3 (67%) | 1/3 (33%) | 1/3 (33%) | 2/3 (67%) | 0장 |"), markdown);
        assertTrue(markdown.contains("0.03 USD"), markdown);
    }

    @Test
    void resultsRowEscapesCommas() {
        String row = OcrPocReport.resultsCsvRow(new Attempt("p",
                new Truth("a,b.jpg", 1L, null, "x"), result("y, z", null, 1L, Map.of()), null, 5, true));
        assertTrue(row.startsWith("\"a,b.jpg\",p,OK,,5,1,1,CORRECT"), row);
        assertTrue(row.contains("\"y, z\""), row);
        assertFalse(row.contains("null"), row);
    }

    private static OcrResult result(String merchant, LocalDate date, Long total, Map<String, Double> confidence) {
        return new OcrResult(merchant, date, total == null ? null : "KRW", total, List.of(), confidence);
    }

    private static List<Integer> toList(int[] values) {
        return java.util.Arrays.stream(values).boxed().toList();
    }
}
