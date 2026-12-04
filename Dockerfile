# JDK 25는 이 이미지 안에만 있다(이 컴퓨터의 JDK로 짓지 않는다). 짓기 단계는 Gradle 9.9.2가 든 공식 이미지(그 안의 JDK가
# 실행 이미지와 같은 Temurin 25.0.5.1+2 — docs/dependencies.md 1절)라 래퍼와 Gradle 배포판을 받지 않는다.
# 이 컴퓨터의 Docker에는 BuildKit(buildx)이 없어 캐시 마운트 대신 층 캐시를 쓴다: 빌드 파일만 먼저 넣고 의존성을 받아 두면
# 소스만 바뀔 때 그 층을 다시 쓴다.
FROM gradle:9.9.2-jdk25-noble AS build
WORKDIR /src
COPY settings.gradle.kts gradle.properties ./
COPY app/build.gradle.kts app/
COPY analyzer/build.gradle.kts analyzer/
RUN gradle --no-daemon -q :app:dependencies :analyzer:dependencies > /dev/null
COPY app app
COPY analyzer analyzer
RUN gradle --no-daemon -q :app:bootJar :analyzer:installDist

# 코드 해시 표지: scripts/build.sh가 --build-arg CODE_HASH=<scripts/lib.sh의 code_hash>로 준다. 띄우기·실행 스크립트는 짓지 않고
# 이 표지가 지금 코드의 해시와 같은지만 본다(scripts/lib.sh의 require_images). 주지 않고 지으면 빈 표지 — 확인에서 실패한다.
FROM eclipse-temurin:25.0.5.1_2-jre-noble AS app
ARG CODE_HASH
LABEL connection-pool-lab.code-hash=$CODE_HASH
WORKDIR /app
COPY --from=build /src/app/build/libs/app.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]

FROM eclipse-temurin:25.0.5.1_2-jre-noble AS analyzer
ARG CODE_HASH
LABEL connection-pool-lab.code-hash=$CODE_HASH
COPY --from=build /src/analyzer/build/install/analyzer /opt/analyzer
ENTRYPOINT ["/opt/analyzer/bin/analyzer"]

# 테스트만 돌리는 대상(scripts/test.sh): docker build --target test .
# 맨 끝에 둔다 — 레거시 빌더는 대상 앞의 단계를 모두 지으므로, 앞에 두면 앱 이미지를 지을 때마다 테스트가 돈다.
# 테스트가 실패해도 이 단계는 끝낸다 — 결과 XML과 종료 코드를 남겨 scripts/test.sh가 세고 판정한다.
FROM build AS test
RUN gradle --no-daemon test --continue; echo $? > /test-exit-code; \
    mkdir -p /test-results && find . -path '*/build/test-results/test/*.xml' -exec cp {} /test-results/ \;
