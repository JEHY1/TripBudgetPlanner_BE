# 운영 이미지(linux/arm64). 배포 구성은 docs/배포_안내서.md 참고.
#   docker buildx build --platform linux/arm64 -t ghcr.io/jehy1/tripbudgetplanner-be:<commit SHA> .

# JAR은 CPU 구조와 무관하므로 빌드 단계는 빌드하는 컴퓨터의 구조로 돌린다(amd64에서도 QEMU 없이 빠르게 빌드).
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS build
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# 의존성을 먼저 받아 소스만 바뀐 빌드에서 다시 쓴다
RUN sh ./mvnw -B -q dependency:go-offline
COPY src/main/ src/main/
RUN sh ./mvnw -B -q -DskipTests package \
    && java -Djarmode=tools -jar target/TripBudgetPlanner-*.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre-noble
RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --create-home --home-dir /home/app --shell /usr/sbin/nologin app \
    # 멀티파트 임시 폴더(user.home/uploads)와 영수증 볼륨 자리. 이름 있는 볼륨은 처음 만들 때 이 소유권을 이어받는다
    && install -d -o app -g app -m 0700 /home/app/uploads /data /data/receipts
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER app

# 힙은 컨테이너 메모리 한도의 60%. 나머지는 메타스페이스, 스레드, 이미지 디코딩 같은 힙 밖 메모리 몫이다.
# 메모리가 바닥나면 반쯤 죽은 채 남지 않고 종료해 재시작 정책이 다시 띄운다.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true"
EXPOSE 8080
# DB까지 확인한다(/actuator/health는 DB가 끊기면 503)
HEALTHCHECK --interval=15s --timeout=12s --start-period=180s --start-interval=3s --retries=4 \
    CMD ["curl", "--fail", "--silent", "--output", "/dev/null", "--max-time", "11", "http://127.0.0.1:8080/actuator/health"]
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
