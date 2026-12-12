# 빌드 스테이지
FROM gradle:jdk21 AS builder
WORKDIR /app
# 빌드 컨텍스트는 저장소 루트다(compose: context: . / dockerfile: backend/Dockerfile) —
# build.gradle 이 ../proto 를 읽어야 해서. backend/ 는 /app 에, proto/ 는 그 옆에 둔다.
COPY backend/ .
COPY proto/ ../proto/
RUN chmod +x ./gradlew
RUN ./gradlew bootJar -x test --no-daemon

# 실행 스테이지
FROM eclipse-temurin:21-jre
# root 로 돌지 않는다(2026-12-11, 보안 점검) — 앱이 뚫려도 컨테이너 안 root 권한·호스트 볼륨 전체 쓰기를 얻지 못하게.
# UID/GID 10001 은 세 이미지(backend·ai-server·admin-web) 공통이다. 쓰기가 필요한 호스트 폴더(피드 사진·기준 영상)는
# infra/host/deploy.sh 가 이 번호로 소유자를 맞춘다 — 번호를 바꾸면 거기도 같이 바꾼다.
RUN groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=builder /app/build/libs/*.jar app.jar

EXPOSE 8080
EXPOSE 6565

# 컨테이너 인지형 힙 옵션을 compose 에서 주입할 자리 (#570). 고정 ENTRYPOINT 였을 때는
# -XX:MaxRAMPercentage 같은 옵션을 넣을 방법이 없어, mem_limit 을 걸어도 JVM 힙은 그 값을
# 몰랐다. 기본값은 빈 문자열 — compose 가 안 주면 지금까지와 동일하게 동작한다.
ENV JAVA_OPTS=""
USER 10001:10001
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
