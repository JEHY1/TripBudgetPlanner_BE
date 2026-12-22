package com.ssafy.planner.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** TourAPI(KorService2) 연동 설정. 서비스 키는 환경변수(TOUR_API_SERVICE_KEY)로만 받는다. */
@ConfigurationProperties(prefix = "ssafy.tourapi")
public class TourApiProperties {
    private String serviceKey = "";
    private String baseUrl = "https://apis.data.go.kr/B551011/KorService2";
    private String mobileApp = "TripBudgetPlanner";
    private String source = "TOURAPI_KOR2";
    private boolean syncEnabled = true;
    private boolean initialLoadEnabled = true;
    private int maxCallsPerRun = 800;
    private int maxCallsPerDay = 1000;
    private int festivalMaxCallsPerDay = 60;
    private int detailMaxCallsPerDay = 100;
    private boolean feeEnabled = false;
    private int feeMaxCallsPerDay = 40;
    private int feeMaxCallsPerUserPerDay = 15;
    private Duration feeRetryInterval = Duration.ofMinutes(10);
    private int pageSize = 100;
    private int maxAttempts = 3;
    private Duration initialBackoff = Duration.ofSeconds(2);
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(20);
    private List<String> contentTypeIds = List.of("12", "14", "15", "25", "28", "32", "38", "39");
    private boolean storeImageUrl = true;
    private int fullRescanIntervalDays = 7;
    private double deactivationMaxRatio = 0.2;

    public int getFullRescanIntervalDays() {
        return fullRescanIntervalDays;
    }

    public void setFullRescanIntervalDays(int fullRescanIntervalDays) {
        this.fullRescanIntervalDays = fullRescanIntervalDays;
    }

    public double getDeactivationMaxRatio() {
        return deactivationMaxRatio;
    }

    public void setDeactivationMaxRatio(double deactivationMaxRatio) {
        this.deactivationMaxRatio = deactivationMaxRatio;
    }

    public boolean hasServiceKey() {
        return serviceKey != null && !serviceKey.isBlank();
    }

    public String getServiceKey() {
        return serviceKey;
    }

    public void setServiceKey(String serviceKey) {
        this.serviceKey = serviceKey;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getMobileApp() {
        return mobileApp;
    }

    public void setMobileApp(String mobileApp) {
        this.mobileApp = mobileApp;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public boolean isSyncEnabled() {
        return syncEnabled;
    }

    public void setSyncEnabled(boolean syncEnabled) {
        this.syncEnabled = syncEnabled;
    }

    /** 기동 직후 관광지가 비어 있으면 백그라운드에서 최초 적재할지(결정 D23). 02:00 스케줄 스위치와 따로 둔다. */
    public boolean isInitialLoadEnabled() {
        return initialLoadEnabled;
    }

    public void setInitialLoadEnabled(boolean initialLoadEnabled) {
        this.initialLoadEnabled = initialLoadEnabled;
    }

    public int getMaxCallsPerRun() {
        return maxCallsPerRun;
    }

    public void setMaxCallsPerRun(int maxCallsPerRun) {
        this.maxCallsPerRun = maxCallsPerRun;
    }

    /** 모든 용도를 합친 하루 호출 한도. 축제, 소개, 입장료의 몫을 뺀 나머지가 동기화 몫이다(결정 D41). */
    public int getMaxCallsPerDay() {
        return maxCallsPerDay;
    }

    public void setMaxCallsPerDay(int maxCallsPerDay) {
        this.maxCallsPerDay = maxCallsPerDay;
    }

    public int getFestivalMaxCallsPerDay() {
        return festivalMaxCallsPerDay;
    }

    public void setFestivalMaxCallsPerDay(int festivalMaxCallsPerDay) {
        this.festivalMaxCallsPerDay = festivalMaxCallsPerDay;
    }

    public int getDetailMaxCallsPerDay() {
        return detailMaxCallsPerDay;
    }

    public void setDetailMaxCallsPerDay(int detailMaxCallsPerDay) {
        this.detailMaxCallsPerDay = detailMaxCallsPerDay;
    }

    /** 입장료 안내 조회(결정 D47). */
    public boolean isFeeEnabled() {
        return feeEnabled;
    }

    public void setFeeEnabled(boolean feeEnabled) {
        this.feeEnabled = feeEnabled;
    }

    public int getFeeMaxCallsPerDay() {
        return feeMaxCallsPerDay;
    }

    public void setFeeMaxCallsPerDay(int feeMaxCallsPerDay) {
        this.feeMaxCallsPerDay = feeMaxCallsPerDay;
    }

    /** 사용자 한 명이 24시간에 쓸 수 있는 입장료 호출 수. */
    public int getFeeMaxCallsPerUserPerDay() {
        return feeMaxCallsPerUserPerDay;
    }

    public void setFeeMaxCallsPerUserPerDay(int feeMaxCallsPerUserPerDay) {
        this.feeMaxCallsPerUserPerDay = feeMaxCallsPerUserPerDay;
    }

    /** 입장료 조회가 실패한 뒤 다시 부르기까지의 시간. */
    public Duration getFeeRetryInterval() {
        return feeRetryInterval;
    }

    public void setFeeRetryInterval(Duration feeRetryInterval) {
        this.feeRetryInterval = feeRetryInterval;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getInitialBackoff() {
        return initialBackoff;
    }

    public void setInitialBackoff(Duration initialBackoff) {
        this.initialBackoff = initialBackoff;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public List<String> getContentTypeIds() {
        return contentTypeIds;
    }

    public void setContentTypeIds(List<String> contentTypeIds) {
        this.contentTypeIds = contentTypeIds;
    }

    public boolean isStoreImageUrl() {
        return storeImageUrl;
    }

    public void setStoreImageUrl(boolean storeImageUrl) {
        this.storeImageUrl = storeImageUrl;
    }
}
