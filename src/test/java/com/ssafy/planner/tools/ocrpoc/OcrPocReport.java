package com.ssafy.planner.tools.ocrpoc;

import com.ssafy.planner.external.ReceiptOcrClient;
import com.ssafy.planner.external.ReceiptOcrClient.OcrResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 영수증 OCR PoC의 순수 로직: 정답 CSV 읽기, 필드 비교, 제공자별 집계, 표(Markdown/CSV) 만들기.
 * 파일·네트워크는 {@link ReceiptOcrPoc}가 맡는다.
 */
final class OcrPocReport {
    static final List<String> FIELDS = List.of(
            ReceiptOcrClient.FIELD_TOTAL_AMOUNT,
            ReceiptOcrClient.FIELD_TRANSACTION_DATE,
            ReceiptOcrClient.FIELD_MERCHANT_NAME);
    /** 신뢰도 분포 구간(하한 포함). */
    static final double[] BUCKETS = {0.0, 0.5, 0.8, 0.9, 0.95};
    static final double HIGH_CONFIDENCE = 0.9;

    private OcrPocReport() {
    }

    /** 정답 한 줄. 모르는 값은 null(비교에서 제외). */
    record Truth(String file, Long totalAmount, LocalDate transactionDate, String merchantName) {
    }

    /** 이미지 한 장 × 제공자 한 곳의 호출 결과. 실패면 result는 null, errorCode가 있다. */
    record Attempt(String provider, Truth truth, OcrResult result, String errorCode, long latencyMillis, boolean billable) {
        boolean succeeded() {
            return result != null;
        }
    }

    enum Match { CORRECT, WRONG, MISSING, NO_TRUTH }

    // ---------------------------------------------------------------- 정답 CSV

    /**
     * 헤더 `file,total_amount,transaction_date,merchant_name`(UTF-8, BOM 허용). 금액은 쉼표·원 표기 허용,
     * 날짜는 yyyy-MM-dd. 빈 칸은 "정답 모름". `#`으로 시작하는 줄은 주석.
     */
    static List<Truth> readTruth(Reader reader) throws IOException {
        List<Truth> truths = new ArrayList<>();
        BufferedReader lines = new BufferedReader(reader);
        String line;
        List<String> header = null;
        int lineNo = 0;
        while ((line = lines.readLine()) != null) {
            lineNo++;
            if (lineNo == 1 && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (line.isBlank() || line.stripLeading().startsWith("#")) {
                continue;
            }
            List<String> cells = parseCsvLine(line);
            if (header == null) {
                header = cells.stream().map(cell -> cell.strip().toLowerCase(Locale.ROOT)).toList();
                for (String required : List.of("file", "total_amount", "transaction_date", "merchant_name")) {
                    if (!header.contains(required)) {
                        throw new IllegalArgumentException("정답 CSV 헤더에 " + required + " 열이 없습니다. 헤더: " + header);
                    }
                }
                continue;
            }
            String file = cell(cells, header, "file");
            if (file == null) {
                throw new IllegalArgumentException("정답 CSV " + lineNo + "행: file이 비어 있습니다.");
            }
            String amount = cell(cells, header, "total_amount");
            String date = cell(cells, header, "transaction_date");
            Long totalAmount = null;
            if (amount != null) {
                String digits = amount.replaceAll("[^0-9-]", "");
                if (digits.isEmpty()) {
                    throw new IllegalArgumentException("정답 CSV " + lineNo + "행: total_amount를 읽을 수 없습니다.");
                }
                totalAmount = Long.parseLong(digits);
            }
            LocalDate transactionDate = null;
            if (date != null) {
                try {
                    transactionDate = LocalDate.parse(date);
                } catch (DateTimeParseException exception) {
                    throw new IllegalArgumentException("정답 CSV " + lineNo + "행: transaction_date는 yyyy-MM-dd 형식이어야 합니다.");
                }
            }
            truths.add(new Truth(file, totalAmount, transactionDate, cell(cells, header, "merchant_name")));
        }
        if (header == null) {
            throw new IllegalArgumentException("정답 CSV가 비어 있습니다.");
        }
        return truths;
    }

    private static String cell(List<String> cells, List<String> header, String name) {
        int index = header.indexOf(name);
        if (index < 0 || index >= cells.size()) {
            return null;
        }
        String value = cells.get(index).strip();
        return value.isEmpty() ? null : value;
    }

    /** RFC 4180 수준의 한 줄 파서(따옴표 안 쉼표, "" 이스케이프). 줄바꿈이 든 셀은 지원하지 않는다. */
    static List<String> parseCsvLine(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    current.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        cells.add(current.toString());
        return cells;
    }

    static String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            return '"' + text.replace("\"", "\"\"") + '"';
        }
        return text;
    }

    // ---------------------------------------------------------------- 비교

    static Match match(String field, Truth truth, OcrResult result) {
        Object expected = switch (field) {
            case ReceiptOcrClient.FIELD_TOTAL_AMOUNT -> truth.totalAmount();
            case ReceiptOcrClient.FIELD_TRANSACTION_DATE -> truth.transactionDate();
            case ReceiptOcrClient.FIELD_MERCHANT_NAME -> truth.merchantName();
            default -> throw new IllegalArgumentException(field);
        };
        if (expected == null) {
            return Match.NO_TRUTH;
        }
        Object actual = result == null ? null : switch (field) {
            case ReceiptOcrClient.FIELD_TOTAL_AMOUNT -> result.totalAmount();
            case ReceiptOcrClient.FIELD_TRANSACTION_DATE -> result.transactionDate();
            default -> result.merchantName();
        };
        if (actual == null) {
            return Match.MISSING;
        }
        if (ReceiptOcrClient.FIELD_MERCHANT_NAME.equals(field)) {
            return normalizeMerchant((String) expected).equals(normalizeMerchant((String) actual)) ? Match.CORRECT : Match.WRONG;
        }
        return expected.equals(actual) ? Match.CORRECT : Match.WRONG;
    }

    /** 상호 부분 일치(지점명 유무 차이 허용): 정규화한 두 값 중 하나가 다른 하나를 포함. */
    static boolean merchantPartialMatch(Truth truth, OcrResult result) {
        if (truth.merchantName() == null || result == null || result.merchantName() == null) {
            return false;
        }
        String expected = normalizeMerchant(truth.merchantName());
        String actual = normalizeMerchant(result.merchantName());
        return !expected.isEmpty() && !actual.isEmpty() && (expected.contains(actual) || actual.contains(expected));
    }

    /** NFKC, 소문자, 법인 표기((주), 주식회사, ㈜)·공백·문장부호 제거. */
    static String normalizeMerchant(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        normalized = normalized.replace("주식회사", "").replace("(주)", "").replace("(유)", "");
        return normalized.replaceAll("[\\s\\p{Punct}·]", "");
    }

    // ---------------------------------------------------------------- 집계

    record FieldStats(int withTruth, int correct, int wrong, int missing,
                      int[] bucketCounts, int noConfidence,
                      int highTotal, int highCorrect, int lowTotal, int lowCorrect) {
    }

    record ProviderSummary(String provider, int images, int succeeded, Map<String, Integer> errors,
                           Map<String, FieldStats> fields, int merchantPartial,
                           long meanMillis, long p50Millis, long p90Millis, long maxMillis,
                           int billableCalls, int itemsExtracted) {
    }

    static ProviderSummary summarize(String provider, List<Attempt> attempts) {
        List<Attempt> mine = attempts.stream().filter(attempt -> attempt.provider().equals(provider)).toList();
        Map<String, Integer> errors = new TreeMap<>();
        int succeeded = 0;
        int billable = 0;
        int itemsExtracted = 0;
        int merchantPartial = 0;
        for (Attempt attempt : mine) {
            if (attempt.succeeded()) {
                succeeded++;
                if (!attempt.result().items().isEmpty()) {
                    itemsExtracted++;
                }
            } else {
                errors.merge(attempt.errorCode(), 1, Integer::sum);
            }
            if (attempt.billable()) {
                billable++;
            }
            if (merchantPartialMatch(attempt.truth(), attempt.result())) {
                merchantPartial++;
            }
        }
        Map<String, FieldStats> fields = new LinkedHashMap<>();
        for (String field : FIELDS) {
            fields.put(field, fieldStats(field, mine));
        }
        long[] latencies = mine.stream().mapToLong(Attempt::latencyMillis).sorted().toArray();
        return new ProviderSummary(provider, mine.size(), succeeded, errors, fields, merchantPartial,
                latencies.length == 0 ? 0 : Math.round(Arrays.stream(latencies).average().orElse(0)),
                percentile(latencies, 0.5), percentile(latencies, 0.9),
                latencies.length == 0 ? 0 : latencies[latencies.length - 1],
                billable, itemsExtracted);
    }

    private static FieldStats fieldStats(String field, List<Attempt> attempts) {
        int withTruth = 0;
        int correct = 0;
        int wrong = 0;
        int missing = 0;
        int[] buckets = new int[BUCKETS.length];
        int noConfidence = 0;
        int highTotal = 0;
        int highCorrect = 0;
        int lowTotal = 0;
        int lowCorrect = 0;
        for (Attempt attempt : attempts) {
            Match match = match(field, attempt.truth(), attempt.result());
            if (match != Match.NO_TRUTH) {
                withTruth++;
                switch (match) {
                    case CORRECT -> correct++;
                    case WRONG -> wrong++;
                    default -> missing++;
                }
            }
            if (attempt.result() == null || match == Match.MISSING) {
                continue;
            }
            Double confidence = attempt.result().confidence().get(field);
            boolean hasValue = match == Match.CORRECT || match == Match.WRONG
                    || (match == Match.NO_TRUTH && value(field, attempt.result()) != null);
            if (!hasValue) {
                continue;
            }
            if (confidence == null) {
                noConfidence++;
            } else {
                buckets[bucket(confidence)]++;
            }
            if (match == Match.NO_TRUTH) {
                continue;
            }
            if (confidence != null && confidence >= HIGH_CONFIDENCE) {
                highTotal++;
                highCorrect += match == Match.CORRECT ? 1 : 0;
            } else {
                lowTotal++;
                lowCorrect += match == Match.CORRECT ? 1 : 0;
            }
        }
        return new FieldStats(withTruth, correct, wrong, missing, buckets, noConfidence, highTotal, highCorrect, lowTotal, lowCorrect);
    }

    private static Object value(String field, OcrResult result) {
        return switch (field) {
            case ReceiptOcrClient.FIELD_TOTAL_AMOUNT -> result.totalAmount();
            case ReceiptOcrClient.FIELD_TRANSACTION_DATE -> result.transactionDate();
            default -> result.merchantName();
        };
    }

    static int bucket(double confidence) {
        for (int i = BUCKETS.length - 1; i >= 0; i--) {
            if (confidence >= BUCKETS[i]) {
                return i;
            }
        }
        return 0;
    }

    static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int index = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    // ---------------------------------------------------------------- 출력

    /** 단가: 제공자 → (통화, 호출당 단가). 모르면 null. */
    record UnitPrice(String currency, BigDecimal perCall) {
    }

    static String markdown(List<ProviderSummary> summaries, Map<String, UnitPrice> prices) {
        StringBuilder out = new StringBuilder();
        out.append("## 필드별 정확도 (정답이 있는 영수증 기준)\n\n");
        out.append("| 제공자 | 영수증 | 성공 | 합계 | 거래일 | 상호(정규화 일치) | 상호(부분 일치) | 항목 추출 |\n");
        out.append("|---|---:|---:|---:|---:|---:|---:|---:|\n");
        for (ProviderSummary summary : summaries) {
            FieldStats total = summary.fields().get(ReceiptOcrClient.FIELD_TOTAL_AMOUNT);
            FieldStats date = summary.fields().get(ReceiptOcrClient.FIELD_TRANSACTION_DATE);
            FieldStats merchant = summary.fields().get(ReceiptOcrClient.FIELD_MERCHANT_NAME);
            out.append("| ").append(summary.provider())
                    .append(" | ").append(summary.images())
                    .append(" | ").append(summary.succeeded())
                    .append(" | ").append(ratio(total.correct(), total.withTruth()))
                    .append(" | ").append(ratio(date.correct(), date.withTruth()))
                    .append(" | ").append(ratio(merchant.correct(), merchant.withTruth()))
                    .append(" | ").append(ratio(summary.merchantPartial(), merchant.withTruth()))
                    .append(" | ").append(summary.itemsExtracted()).append("장")
                    .append(" |\n");
        }
        out.append("\n오답(값은 있으나 다름) / 누락(값 없음 또는 호출 실패):\n\n");
        out.append("| 제공자 | 필드 | 정답 | 오답 | 누락 |\n|---|---|---:|---:|---:|\n");
        for (ProviderSummary summary : summaries) {
            summary.fields().forEach((field, stats) -> out.append("| ").append(summary.provider())
                    .append(" | ").append(field)
                    .append(" | ").append(stats.correct())
                    .append(" | ").append(stats.wrong())
                    .append(" | ").append(stats.missing()).append(" |\n"));
        }

        out.append("\n## 신뢰도 분포 (값이 나온 필드 수)\n\n");
        out.append("| 제공자 | 필드 | <0.5 | 0.5–0.8 | 0.8–0.9 | 0.9–0.95 | ≥0.95 | 신뢰도 없음 | ≥0.9 정답률 | <0.9(또는 없음) 정답률 |\n");
        out.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (ProviderSummary summary : summaries) {
            summary.fields().forEach((field, stats) -> {
                out.append("| ").append(summary.provider()).append(" | ").append(field);
                for (int count : stats.bucketCounts()) {
                    out.append(" | ").append(count);
                }
                out.append(" | ").append(stats.noConfidence())
                        .append(" | ").append(ratio(stats.highCorrect(), stats.highTotal()))
                        .append(" | ").append(ratio(stats.lowCorrect(), stats.lowTotal()))
                        .append(" |\n");
            });
        }

        out.append("\n## 응답 시간·호출 수·비용 추정\n\n");
        out.append("| 제공자 | 평균 ms | p50 ms | p90 ms | 최대 ms | 과금 대상 호출 | 추정 비용 | 오류 코드 |\n");
        out.append("|---|---:|---:|---:|---:|---:|---|---|\n");
        for (ProviderSummary summary : summaries) {
            UnitPrice price = prices.get(summary.provider());
            String cost = price == null || price.perCall() == null
                    ? "단가 미입력"
                    : price.perCall().multiply(BigDecimal.valueOf(summary.billableCalls())).stripTrailingZeros().toPlainString()
                            + " " + price.currency() + " (" + price.perCall().stripTrailingZeros().toPlainString() + "/건)";
            out.append("| ").append(summary.provider())
                    .append(" | ").append(summary.meanMillis())
                    .append(" | ").append(summary.p50Millis())
                    .append(" | ").append(summary.p90Millis())
                    .append(" | ").append(summary.maxMillis())
                    .append(" | ").append(summary.billableCalls())
                    .append(" | ").append(cost)
                    .append(" | ").append(summary.errors().isEmpty() ? "-" : summary.errors().toString())
                    .append(" |\n");
        }
        out.append("\n- 과금 대상 호출: 공급자에 요청을 보낸 영수증 수(WebP는 JPEG로 바꿔 보냄. 변환 실패 제외, 실패 응답 포함 상한값). Azure는 1장=1쪽으로 본다.\n");
        out.append("- CLOVA Document 플랜은 호출이 없어도 월 기본료가 있다. 표의 비용에는 기본료가 빠져 있다.\n");
        out.append("- Azure F0(무료)은 월 500쪽까지 0원이다. 표의 비용은 S0 단가 기준이다.\n");
        return out.toString();
    }

    static String resultsCsvHeader() {
        return "file,provider,status,error_code,latency_ms,"
                + "truth_total,ocr_total,total_match,conf_total,"
                + "truth_date,ocr_date,date_match,conf_date,"
                + "truth_merchant,ocr_merchant,merchant_match,merchant_partial,conf_merchant,"
                + "ocr_currency,item_count\n";
    }

    static String resultsCsvRow(Attempt attempt) {
        Truth truth = attempt.truth();
        OcrResult result = attempt.result();
        Map<String, Double> confidence = result == null ? Map.of() : result.confidence();
        List<Object> cells = List.of(
                truth.file(), attempt.provider(), attempt.succeeded() ? "OK" : "FAILED",
                nullToEmpty(attempt.errorCode()), attempt.latencyMillis(),
                nullToEmpty(truth.totalAmount()), result == null ? "" : nullToEmpty(result.totalAmount()),
                match(ReceiptOcrClient.FIELD_TOTAL_AMOUNT, truth, result),
                nullToEmpty(confidence.get(ReceiptOcrClient.FIELD_TOTAL_AMOUNT)),
                nullToEmpty(truth.transactionDate()), result == null ? "" : nullToEmpty(result.transactionDate()),
                match(ReceiptOcrClient.FIELD_TRANSACTION_DATE, truth, result),
                nullToEmpty(confidence.get(ReceiptOcrClient.FIELD_TRANSACTION_DATE)),
                nullToEmpty(truth.merchantName()), result == null ? "" : nullToEmpty(result.merchantName()),
                match(ReceiptOcrClient.FIELD_MERCHANT_NAME, truth, result),
                merchantPartialMatch(truth, result),
                nullToEmpty(confidence.get(ReceiptOcrClient.FIELD_MERCHANT_NAME)),
                result == null ? "" : nullToEmpty(result.currency()),
                result == null ? "" : result.items().size());
        StringBuilder row = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                row.append(',');
            }
            row.append(csv(cells.get(i)));
        }
        return row.append('\n').toString();
    }

    private static Object nullToEmpty(Object value) {
        return value == null ? "" : value;
    }

    private static String ratio(int numerator, int denominator) {
        if (denominator == 0) {
            return "-";
        }
        return String.format(Locale.ROOT, "%d/%d (%.0f%%)", numerator, denominator, 100.0 * numerator / denominator);
    }
}
