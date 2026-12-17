package com.ssafy.planner.tools.ocrpoc;

import com.ssafy.planner.config.ReceiptOcrConfiguration;
import com.ssafy.planner.config.ReceiptOcrProperties;
import com.ssafy.planner.external.AzureReceiptOcrClient;
import com.ssafy.planner.external.ClovaReceiptOcrClient;
import com.ssafy.planner.external.ReceiptOcrClient;
import com.ssafy.planner.external.ReceiptOcrClient.OcrResult;
import com.ssafy.planner.external.ReceiptOcrClient.ReceiptOcrException;
import com.ssafy.planner.service.ReceiptOcrImageConverter;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.Attempt;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.ProviderSummary;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.Truth;
import com.ssafy.planner.tools.ocrpoc.OcrPocReport.UnitPrice;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;

/**
 * 영수증 OCR PoC 실행 도구(테스트 소스, 배포물에 포함되지 않음). 이미지 폴더와 정답 CSV를 받아
 * 고른 제공자(기본 clova, azure)를 모두 호출하고 필드별 정확도·신뢰도 분포·응답 시간·호출 수를 표로 낸다.
 *
 * <p>키는 환경변수(CLOVA_OCR_INVOKE_URL, CLOVA_OCR_SECRET, AZURE_DOCINTEL_ENDPOINT, AZURE_DOCINTEL_KEY)로만 받는다.
 * 결과에는 실제 영수증 내용이 들어가므로 저장소 밖 경로에만 쓴다. 실행 방법은 docs/영수증_OCR_PoC_가이드.md.
 */
public final class ReceiptOcrPoc {
    static final String USAGE = """
            사용법: ReceiptOcrPoc --images <이미지 폴더> --truth <정답 CSV> [옵션]
              --out <폴더>              결과 폴더(저장소 밖이어야 함). 기본: ~/trip-budget-planner-ocr-poc/<시각>
              --providers <목록>        쉼표 구분 clova,azure,local. 기본: clova,azure
              --timeout <초>            제공자 호출 한 건 제한 시간. 기본: 30
              --clova-krw-per-call <원> CLOVA 호출당 단가(콘솔 플랜 기준). 없으면 비용 칸은 '단가 미입력'
              --azure-usd-per-page <$>  Azure S0 쪽당 단가. 기본: 0.01 (Korea Central $10/1,000쪽)
              --help
            """;
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private ReceiptOcrPoc() {
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> options;
        try {
            options = parseArgs(args);
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            System.err.print(USAGE);
            System.exit(2);
            return;
        }
        if (options.containsKey("help")) {
            System.out.print(USAGE);
            return;
        }
        try {
            run(options, System::getenv, Path.of("").toAbsolutePath());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            System.err.println("오류: " + exception.getMessage());
            System.exit(1);
        }
    }

    /** 테스트에서 환경변수와 작업 폴더를 바꿔 끼울 수 있게 나눈 본체. 결과 폴더를 돌려준다. */
    static Path run(Map<String, String> options, Function<String, String> env, Path workingDir) throws IOException {
        Path images = requiredDir(options, "images");
        Path truthFile = Path.of(require(options, "truth")).toAbsolutePath().normalize();
        if (!Files.isRegularFile(truthFile)) {
            throw new IllegalArgumentException("정답 CSV가 없습니다: " + truthFile);
        }
        Path repoRoot = findRepoRoot(workingDir);
        Path out = options.containsKey("out")
                ? Path.of(options.get("out")).toAbsolutePath().normalize()
                : Path.of(System.getProperty("user.home"), "trip-budget-planner-ocr-poc", LocalDateTime.now().format(RUN_ID));
        if (repoRoot != null && out.startsWith(repoRoot)) {
            throw new IllegalArgumentException("결과 폴더는 저장소 밖이어야 합니다(실제 영수증 내용 포함): " + out);
        }
        if (repoRoot != null && images.startsWith(repoRoot)) {
            System.err.println("경고: 이미지 폴더가 저장소 안에 있습니다. 커밋되지 않게 저장소 밖으로 옮기는 것을 권장합니다.");
        }

        List<Truth> truths;
        try (Reader reader = Files.newBufferedReader(truthFile, StandardCharsets.UTF_8)) {
            truths = OcrPocReport.readTruth(reader);
        }
        List<String> providers = List.of(options.getOrDefault("providers", "clova,azure").split(","))
                .stream().map(String::strip).filter(name -> !name.isEmpty()).map(name -> name.toLowerCase(Locale.ROOT)).toList();
        ReceiptOcrProperties properties = properties(options, env);
        Map<String, ReceiptOcrClient> clients = new LinkedHashMap<>();
        for (String provider : providers) {
            ReceiptOcrClient client = ReceiptOcrConfiguration.createClient(provider, properties, JsonMapper.builder().build());
            clients.put(client.providerName(), client);
        }

        List<Attempt> attempts = new ArrayList<>();
        int index = 0;
        for (Truth truth : truths) {
            index++;
            Path image = images.resolve(truth.file()).normalize();
            if (!image.startsWith(images) || !Files.isRegularFile(image)) {
                System.err.printf("[%d/%d] %s: 이미지 없음, 건너뜀%n", index, truths.size(), truth.file());
                continue;
            }
            byte[] bytes = Files.readAllBytes(image);
            String mimeType = mimeType(image);
            for (Map.Entry<String, ReceiptOcrClient> entry : clients.entrySet()) {
                Attempt attempt = call(entry.getKey(), entry.getValue(), truth, bytes, mimeType);
                attempts.add(attempt);
                System.out.printf("[%d/%d] %s %s: %s (%d ms)%n", index, truths.size(), truth.file(), entry.getKey(),
                        attempt.succeeded() ? "OK" : attempt.errorCode(), attempt.latencyMillis());
            }
        }

        List<ProviderSummary> summaries = clients.keySet().stream()
                .map(provider -> OcrPocReport.summarize(provider, attempts)).toList();
        Map<String, UnitPrice> prices = new LinkedHashMap<>();
        prices.put(AzureReceiptOcrClient.PROVIDER,
                new UnitPrice("USD", new BigDecimal(options.getOrDefault("azure-usd-per-page", "0.01"))));
        if (options.containsKey("clova-krw-per-call")) {
            prices.put(ClovaReceiptOcrClient.PROVIDER,
                    new UnitPrice("KRW", new BigDecimal(options.get("clova-krw-per-call"))));
        }
        String summary = "# 영수증 OCR PoC 결과 (" + LocalDateTime.now().withNano(0) + ")\n\n"
                + "- 정답 CSV 행: " + truths.size() + ", 제공자: " + String.join(", ", clients.keySet()) + "\n\n"
                + OcrPocReport.markdown(summaries, prices);

        Files.createDirectories(out);
        Files.writeString(out.resolve("summary.md"), summary, StandardCharsets.UTF_8);
        try (Writer writer = Files.newBufferedWriter(out.resolve("results.csv"), StandardCharsets.UTF_8)) {
            writer.write('\uFEFF'); // Excel에서 한글이 깨지지 않게 BOM
            writer.write(OcrPocReport.resultsCsvHeader());
            for (Attempt attempt : attempts) {
                writer.write(OcrPocReport.resultsCsvRow(attempt));
            }
        }
        System.out.println();
        System.out.println(summary);
        System.out.println("결과 파일: " + out.resolve("summary.md") + ", " + out.resolve("results.csv"));
        return out;
    }

    private static final ReceiptOcrImageConverter CONVERTER = new ReceiptOcrImageConverter();

    /** 운영과 같이 제공자가 받지 않는 형식(WebP 등)은 JPEG로 바꿔 보낸다. 변환 시간은 응답 시간에 넣지 않는다. */
    static Attempt call(String provider, ReceiptOcrClient client, Truth truth, byte[] bytes, String mimeType) {
        ReceiptOcrImageConverter.OcrImage image;
        try {
            image = CONVERTER.prepare(bytes, mimeType, client::accepts);
        } catch (ReceiptOcrException exception) {
            return new Attempt(provider, truth, null, exception.code(), 0, false);
        }
        long started = System.nanoTime();
        OcrResult result = null;
        String errorCode = null;
        try {
            result = client.recognize(image.bytes(), image.mimeType());
        } catch (ReceiptOcrException exception) {
            errorCode = exception.code();
        } catch (RuntimeException exception) {
            errorCode = "OCR_INTERNAL_ERROR";
        }
        // 변환 뒤에도 JPEG/PNG가 아니면 공급자가 요청 전에 거절한다. local은 외부 호출이 없다.
        boolean billable = !"local-noop".equals(provider)
                && ("image/jpeg".equals(image.mimeType()) || "image/png".equals(image.mimeType()));
        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        return new Attempt(provider, truth, result, errorCode, millis, billable);
    }

    static ReceiptOcrProperties properties(Map<String, String> options, Function<String, String> env) {
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        properties.setTimeout(Duration.ofSeconds(Long.parseLong(options.getOrDefault("timeout", "30"))));
        properties.getClova().setInvokeUrl(nullToEmpty(env.apply("CLOVA_OCR_INVOKE_URL")));
        properties.getClova().setSecret(nullToEmpty(env.apply("CLOVA_OCR_SECRET")));
        properties.getAzure().setEndpoint(nullToEmpty(env.apply("AZURE_DOCINTEL_ENDPOINT")));
        properties.getAzure().setKey(nullToEmpty(env.apply("AZURE_DOCINTEL_KEY")));
        return properties;
    }

    static String mimeType(Path image) {
        String name = image.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        return "application/octet-stream";
    }

    static Map<String, String> parseArgs(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("알 수 없는 인자: " + arg);
            }
            String name = arg.substring(2);
            if ("help".equals(name)) {
                options.put(name, "true");
                continue;
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException(arg + " 값이 없습니다.");
            }
            options.put(name, args[++i]);
        }
        return options;
    }

    /** 작업 폴더에서 위로 올라가며 .git(폴더 또는 worktree 파일)이 있는 곳을 찾는다. */
    static Path findRepoRoot(Path start) {
        for (Path dir = start.toAbsolutePath().normalize(); dir != null; dir = dir.getParent()) {
            if (Files.exists(dir.resolve(".git"))) {
                return dir;
            }
        }
        return null;
    }

    private static Path requiredDir(Map<String, String> options, String name) {
        Path dir = Path.of(require(options, name)).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("폴더가 없습니다: " + dir);
        }
        return dir;
    }

    private static String require(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("--" + name + " 값이 필요합니다.");
        }
        return value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
