# 영수증 OCR 설정·PoC 가이드 (Azure 확정)

> **공급자 확정(결정 D24, 2026-12-18)**: 영수증 OCR은 **Azure AI Document Intelligence `prebuilt-receipt`**를 쓴다. 소유자가 확정했고 키와 엔드포인트를 발급받았다.
>
> - CLOVA와의 비교 PoC는 실행하지 않았고 **필수가 아니다**.
> - **실제 영수증 정확도는 아직 확인하지 않았다.** 확인하려면 아래 PoC 도구를 Azure 단독(`--providers azure`)으로 실행한다.
> - CLOVA 코드는 선택 가능한 대체 구현으로 남아 있다. 이 문서의 CLOVA 설명은 그때만 필요하다.
> - 운영 전 할 일은 [5절](#5-데이터-보관학습-정책과-운영-전-할-일)에 있다.

PoC 도구는 Azure 단독 정확도 확인과 두 공급자 비교에 모두 쓸 수 있다. 비교할 때는 같은 국내 영수증 약 30장을 NAVER CLOVA OCR 영수증 모델과 Azure Document Intelligence `prebuilt-receipt`(Korea Central)에 넣고, 상호·거래일·합계 정답률, 신뢰도 분포, 응답 시간, 호출 수(비용)를 비교한다.

> **개인정보 주의**: PoC는 실제 영수증 이미지를 외부 제공자에게 보낸다. 영수증에는 카드번호 일부, 승인번호, 가맹점 주소, 구매 내역이 들어 있다. 팀원 본인 영수증 중 공유에 동의한 것만 쓰고, 이미지·정답 CSV·결과는 **저장소 밖**에 둔다. 아래 [데이터 보관·학습 정책](#5-데이터-보관학습-정책과-운영-전-할-일) 확인.

## 1. 애플리케이션 설정 (공급자 선택)

`ReceiptOcrClient` 구현은 `ssafy.receipt.ocr.provider`로 고른다. 기본값은 외부 호출이 없는 `local`(`local-noop`)이므로 확정 공급자인 Azure를 쓰려면 아래 세 값을 설정한다.

```dotenv
RECEIPT_OCR_PROVIDER=azure
AZURE_DOCINTEL_ENDPOINT=https://<리소스>.cognitiveservices.azure.com
AZURE_DOCINTEL_KEY=<리소스 키>
```

| 환경변수 | 설명 |
|---|---|
| `RECEIPT_OCR_PROVIDER` | `azure`(확정 공급자) \| `local`(기본값) \| `clova`(대체 구현). azure/clova를 골랐는데 키가 비어 있으면 기동이 실패한다 |
| `RECEIPT_OCR_TIMEOUT` | 호출 한 건 제한(기본 `PT15S`). Azure는 분석 요청+결과 조회 전체. 넘으면 `OCR_TIMEOUT` |
| `AZURE_DOCINTEL_ENDPOINT` | Document Intelligence 리소스 엔드포인트(`https://<리소스>.cognitiveservices.azure.com`). 리소스 지역은 **Korea Central** 기준 |
| `AZURE_DOCINTEL_KEY` | 리소스의 KEY 1 또는 KEY 2. `Ocp-Apim-Subscription-Key` 헤더로 보낸다 |
| `CLOVA_OCR_INVOKE_URL` | (clova를 고를 때만) CLOVA OCR 콘솔 → Document 도메인(영수증) → API Gateway 연동의 Invoke URL. `.../custom/v1/{domainId}/{invokeKey}/document/receipt` 까지 |
| `CLOVA_OCR_SECRET` | (clova를 고를 때만) 같은 화면의 Secret Key. `X-OCR-SECRET` 헤더로 보낸다 |

키는 환경변수나 커밋하지 않는 `.env`로만 넣는다(이름은 `.env.example`). 키·이미지·응답 본문은 로그와 예외 메시지에 남기지 않는다.

### 정규화 결과

| 계약 필드 | CLOVA 영수증 V2 | Azure prebuilt-receipt (2024-11-30) |
|---|---|---|
| `merchantName` | `storeInfo.name.formatted.value`(없으면 `text`) | `MerchantName.valueString`(없으면 `content`) |
| `transactionDate` | `paymentInfo.date.formatted.{year,month,day}` | `TransactionDate.valueDate` |
| `totalAmount` | `totalPrice.price.formatted.value`(없으면 `text`의 숫자) | `Total.valueCurrency.amount`(정수로 반올림) |
| `currency` | 응답에 없음. 금액이 있고 추정 언어가 `ko`면 `KRW`(신뢰도 없음 → 검토 대상) | `Total.valueCurrency.currencyCode` |
| 항목 | `subResults[].items[]`의 name, count, price.price | `Items.valueArray[].valueObject`의 Description, Quantity, TotalPrice(없으면 Price) |
| `confidence` | 각 필드의 `confidenceScore` | 각 필드의 `confidence` |

- `confidence`의 키는 `merchantName`, `transactionDate`, `totalAmount`, `currency`, `items`(항목 신뢰도 중 최솟값)다. 값이 없거나 제공자가 신뢰도를 주지 않은 필드는 키가 빠진다(FE는 "검토 필요"로 표시).
- 항목은 계약 응답(`Receipt`)에 아직 노출하지 않고 `receipts.ocr_payload`에 `{provider, items:[{name, quantity, amount}]}`로만 저장한다. 원시 응답은 저장하지 않는다(데이터 모델 3.6). 마이그레이션은 필요 없다.
- 실패 코드(`receipts.ocr_error_code`): `OCR_TIMEOUT`, `OCR_RATE_LIMITED`(CLOVA 400 + 0023/0025, HTTP 429, Azure 403 사용량 소진), `OCR_PROVIDER_AUTH_FAILED`(401/403, CLOVA 0002), `OCR_PROVIDER_ERROR`(그 밖의 4xx/5xx, 통신 오류, Azure 분석이 이미지와 무관한 오류로 실패), `OCR_UNREADABLE`(CLOVA `inferResult`≠SUCCESS, Azure 400 또는 `status`=failed의 원인이 이미지인 경우: `InvalidContent`, `InvalidContentDimensions`, `InvalidContentLength`, `UnsupportedContent`), `OCR_IMAGE_CONVERSION_FAILED`(WebP 등을 JPEG로 바꾸지 못함: 손상·잘린 파일, 한 변 10,000px 또는 4천만 화소 초과), `OCR_UNSUPPORTED_IMAGE`(변환 뒤에도 JPEG/PNG가 아님, 정상 흐름에서는 나오지 않음), 기존 `IMAGE_NOT_AVAILABLE`, `OCR_INTERNAL_ERROR`.
- 운영 로그(결정 D26): 실패마다 `Receipt OCR failed: code=... provider=... httpStatus=... receiptId=...` 한 줄을 남긴다. `OCR_PROVIDER_AUTH_FAILED`는 ERROR이므로 알림을 걸고, 키와 엔드포인트가 같은 리소스의 값인지 확인한다. 한도·공급자 오류·시간 초과는 WARN, 사진 문제는 INFO다. 키·엔드포인트·이미지·응답 본문은 남기지 않는다.
- **WebP는 OCR 직전에 JPEG로 변환한다(결정 D17)**: 계약 업로드 형식에는 WebP가 있지만 CLOVA 영수증(jpg/png/pdf/tiff)과 Azure(JPEG/PNG/BMP/TIFF/HEIF/PDF) 모두 WebP를 받지 않는다. 처리기(`ReceiptOcrProcessor`)가 제공자가 받지 않는 형식(`ReceiptOcrClient.accepts`)을 `ReceiptOcrImageConverter`로 JPEG(품질 0.92, 투명 영역은 흰 배경 합성, 애니메이션은 첫 프레임)로 바꿔 보낸다. **저장된 원본 이미지는 그대로**이고 변환본은 메모리에서만 쓰고 저장하지 않는다. 변환에 실패하면 제공자를 부르지 않고 `OCR_IMAGE_CONVERSION_FAILED`로 FAILED가 되어 기존 재시도·직접 입력 흐름을 탄다. `local` 제공자는 이미지를 보지 않으므로 변환하지 않는다.
- WebP 디코딩은 JDK ImageIO가 지원하지 않아 TwelveMonkeys `imageio-webp`(BSD-3-Clause, 순수 Java, 네이티브 라이브러리 없음)를 쓴다.
- CLOVA는 계정당 권장 1 TPS라 클라이언트가 호출 사이에 1초 간격을 둔다(`ssafy.receipt.ocr.clova.min-interval`).

## 2. PoC 준비물

1. **키**: Azure 단독이면 위 표의 Azure 2개만 있으면 된다. Azure는 F0(무료, 월 500쪽)로 충분하다. CLOVA와 비교할 때만 CLOVA 2개가 더 필요하다(CLOVA Document OCR은 사전 신청·승인이 필요하고 월 기본료가 있다).
2. **영수증 이미지 약 30장**: JPEG, PNG 또는 WebP(WebP는 운영과 같이 JPEG로 바꿔 보낸다. 변환 시간은 응답 시간에 넣지 않고, 변환 실패는 `OCR_IMAGE_CONVERSION_FAILED`로 집계되며 과금 호출에서 빠진다). 카드 단말기 감열지, 간이영수증, 손상·기울어짐 등을 섞는다. 저장소 밖 폴더에 둔다(예: `D:/ocr-poc/images`).
3. **정답 CSV**: 아래 양식, UTF-8(엑셀의 "CSV UTF-8" 저장 가능, BOM 허용).

### 정답 CSV 양식

```csv
file,total_amount,transaction_date,merchant_name
# file은 이미지 폴더 기준 파일 이름. 빈 칸은 '정답 모름'으로 비교에서 뺀다.
r01.jpg,15500,2026-12-17,예시커피 강남점
r02.png,"12,300",2026-12-16,(주)예시마트
r03.jpg,8000,,
```

| 열 | 형식 | 비교 방법 |
|---|---|---|
| `file` | 이미지 파일 이름(필수) | 폴더에 없으면 건너뛰고 경고 |
| `total_amount` | 결제 총액 정수. `15,500`, `15500원`도 허용 | 정수 완전 일치 |
| `transaction_date` | `yyyy-MM-dd` | 완전 일치 |
| `merchant_name` | 영수증에 찍힌 상호 | **정규화 일치**: NFKC·소문자, `(주)`/`주식회사`/`(유)`·공백·문장부호 제거 후 같음. **부분 일치**: 정규화한 값끼리 한쪽이 다른 쪽을 포함(지점명 유무 차이 허용) |

- 헤더 이름은 위와 같아야 하고 열 순서는 자유다. `#`로 시작하는 줄은 주석이다. 셀 안 줄바꿈은 지원하지 않는다.

## 3. 실행 방법

실행 도구는 테스트 소스의 `com.ssafy.planner.tools.ocrpoc.ReceiptOcrPoc`(main)이다. 배포 jar에는 들어가지 않고, Spring 컨텍스트·DB를 띄우지 않는다. 저장소 루트에서 실행한다.

**Azure 단독 정확도 확인** (CLOVA 키 불필요)

```bash
# bash (Git Bash) — 키는 현재 셸에만 넣는다
export AZURE_DOCINTEL_ENDPOINT='https://<리소스>.cognitiveservices.azure.com'
export AZURE_DOCINTEL_KEY='...'

./mvnw -q test-compile exec:java \
  -Dexec.mainClass=com.ssafy.planner.tools.ocrpoc.ReceiptOcrPoc \
  -Dexec.classpathScope=test \
  "-Dexec.args=--providers azure --images D:/ocr-poc/images --truth D:/ocr-poc/truth.csv --out D:/ocr-poc/out"
```

```powershell
# PowerShell
$env:AZURE_DOCINTEL_ENDPOINT = '...'; $env:AZURE_DOCINTEL_KEY = '...'
./mvnw -q test-compile exec:java "-Dexec.mainClass=com.ssafy.planner.tools.ocrpoc.ReceiptOcrPoc" "-Dexec.classpathScope=test" "-Dexec.args=--providers azure --images D:/ocr-poc/images --truth D:/ocr-poc/truth.csv --out D:/ocr-poc/out"
```

**CLOVA와 비교** (선택)

```bash
# bash (Git Bash) — 키는 현재 셸에만 넣는다
export CLOVA_OCR_INVOKE_URL='https://....apigw.ntruss.com/custom/v1/..../document/receipt'
export CLOVA_OCR_SECRET='...'
export AZURE_DOCINTEL_ENDPOINT='https://<리소스>.cognitiveservices.azure.com'
export AZURE_DOCINTEL_KEY='...'

./mvnw -q test-compile exec:java \
  -Dexec.mainClass=com.ssafy.planner.tools.ocrpoc.ReceiptOcrPoc \
  -Dexec.classpathScope=test \
  "-Dexec.args=--images D:/ocr-poc/images --truth D:/ocr-poc/truth.csv --out D:/ocr-poc/out --clova-krw-per-call 100"
```

```powershell
# PowerShell
$env:CLOVA_OCR_INVOKE_URL = '...'; $env:CLOVA_OCR_SECRET = '...'
$env:AZURE_DOCINTEL_ENDPOINT = '...'; $env:AZURE_DOCINTEL_KEY = '...'
./mvnw -q test-compile exec:java "-Dexec.mainClass=com.ssafy.planner.tools.ocrpoc.ReceiptOcrPoc" "-Dexec.classpathScope=test" "-Dexec.args=--images D:/ocr-poc/images --truth D:/ocr-poc/truth.csv --out D:/ocr-poc/out"
```

| 옵션 | 기본값 | 설명 |
|---|---|---|
| `--images` | (필수) | 이미지 폴더 |
| `--truth` | (필수) | 정답 CSV |
| `--out` | `~/trip-budget-planner-ocr-poc/<시각>` | 결과 폴더. **저장소 안 경로면 실행을 거부**한다 |
| `--providers` | `clova,azure` | 쉼표 구분. Azure만 확인하려면 `azure`를 지정한다(생략하면 CLOVA 키도 필요). `local`은 외부 호출 없이 도구 동작만 확인할 때 쓴다 |
| `--timeout` | `30` | 호출 한 건 제한(초). 앱 기본(15초)보다 넉넉하게 잡아 시간 분포를 본다 |
| `--clova-krw-per-call` | 없음 | CLOVA 플랜의 호출당 단가(원). 없으면 비용 칸은 "단가 미입력" |
| `--azure-usd-per-page` | `0.01` | Azure S0 단가(Korea Central $10/1,000쪽) |

키 없이 동작만 확인하려면 `--providers local`로 실행한다(외부 호출 없음, 정답률 0%로 나옴).

CLOVA를 포함하면 1 TPS 간격 때문에 30장 기준 1~2분 정도 걸린다. 영수증은 순서대로 한 장씩, 제공자마다 한 번씩 호출한다(재시도 없음).

## 4. 결과 읽기

결과 폴더에 두 파일이 생기고, `summary.md` 내용은 콘솔에도 출력된다.

- `summary.md`
  - **필드별 정확도**: 제공자별 성공 수, 합계·거래일·상호(정규화/부분) 정답률, 항목을 추출한 영수증 수. 분모는 그 필드의 정답이 있는 영수증 수이고, 호출 실패는 누락으로 센다.
  - **오답/누락**: 값을 잘못 읽은 것과 아예 못 읽은 것을 나눈다. 오답이 많으면 자동 채움이 위험하고, 누락은 사용자가 입력하면 된다.
  - **신뢰도 분포**: 값이 나온 필드의 신뢰도 구간별 개수, 신뢰도가 없는 개수, `≥0.9`일 때와 그 미만일 때의 정답률. "검토 필요" 표시 기준값을 정하는 근거로 쓴다.
  - **응답 시간·호출 수·비용**: 평균, p50, p90, 최대(ms), 과금 대상 호출 수, 추정 비용, 오류 코드별 건수. CLOVA 월 기본료는 비용에 들어 있지 않다.
- `results.csv`: 영수증 × 제공자 한 줄. 정답값·추출값·일치 여부·신뢰도를 함께 적는다(엑셀용 BOM 포함). **실제 영수증 내용이 들어 있으니 공유 범위를 제한하고 PoC 후 삭제한다.**

판단 기준 예시: 합계 정답률이 가장 중요하고(소비 금액), 다음이 거래일, 상호 순이다. 두 공급자를 비교했다면, 정답률 차이가 작으면 고정비(CLOVA 기본료)와 승인 일정이 결정 요인이다.

## 5. 데이터 보관·학습 정책과 운영 전 할 일

(2026-12-18 공식 문서 기준, 추천 보고서 6절 출처. PoC 직전에 다시 확인한다.)

| 제공자 | 이미지·결과 보관 | 학습·개선 사용 | 처리 위치 |
|---|---|---|---|
| NAVER CLOVA OCR | 전송한 이미지·문서를 클라우드에 저장하지 않음. 텍스트 결과는 로그에 넣지 않고 호출 접근 이력만 보관 | 엔진 개선·패턴 분석에 쓰지 않음. 단, 고객 동의를 받으면 내부 분석하는 절차가 있음(동의하지 않는다) | 국내(NCP) |
| Azure Document Intelligence | 입력과 분석 결과를 분석 완료 후 **최대 24시간 보관** 뒤 삭제 | 다른 목적으로 쓰지 않음 | Korea Central 리소스 |

운영 전 할 일(결정 D24):

- [ ] 개인정보 처리방침에 "영수증 이미지 OCR 처리 위탁: Microsoft(Azure AI Document Intelligence)"를 추가한다(요구사항 명세 8장 4번·8번).
- [ ] Azure가 입력 이미지와 분석 결과를 **최대 24시간 보관**한다는 점을 처리방침에 반영한다. 앱에서 영수증이나 이미지를 바로 지워도 Azure 쪽 사본은 이 시간 동안 남을 수 있다.
- [ ] 리소스 지역이 Korea Central인지 확인한다(처리 위치 안내의 근거).
- [ ] 실제 영수증 정확도를 확인한다(아직 하지 않음).
- [ ] 운영 비밀 저장소에 Azure 설정을 등록하고 `RECEIPT_OCR_PROVIDER=azure`로 켠다.

## 6. 커밋 금지

- 영수증 이미지, 정답 CSV, `results.csv`/`summary.md`는 커밋하지 않는다. 도구는 저장소 안 결과 경로를 거부하고, 실수로 저장소에 둘 때를 대비해 `.gitignore`에 `ocr-poc/`, `ocr-poc-*/`, `receipts-poc/`를 넣었다.
- 키는 셸 환경변수나 `.env`(이미 무시됨)에만 둔다.
