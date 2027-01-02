# 빌드 스테이지
# 다이제스트까지 고정한다 — 같은 커밋이면 언제 구워도 같은 바탕이다. 새 판은 Dependabot 이 PR 로 올린다(.github/dependabot.yml).
# Gradle 은 gradlew 가 정한 판을 받아 쓰므로 gradle 이미지가 아니라 JDK 만 있으면 된다.
FROM eclipse-temurin:21-jdk@sha256:a23dfdaf46f0fed2a5332565fe504fc02cfe0149ca68f6a58722ab96020cf68d AS builder
WORKDIR /app
# 빌드 컨텍스트는 저장소 루트다(compose: context: . / dockerfile: backend/Dockerfile) —
# build.gradle 이 ../proto 를 읽어야 해서. backend/ 는 /app 에, proto/ 는 그 옆에 둔다.
#
# 빌드 설정만 먼저 복사해 Gradle 과 라이브러리를 받는다. 이 파일들이 그대로면 코드가 바뀌어도 이 단계는 캐시를 쓴다.
COPY backend/gradlew backend/build.gradle backend/settings.gradle ./
COPY backend/gradle/ gradle/
RUN chmod +x ./gradlew && ./gradlew downloadBuildDependencies --no-daemon
COPY backend/ .
COPY proto/ ../proto/
RUN chmod +x ./gradlew && ./gradlew bootJar -x test --no-daemon
# jar 를 라이브러리(lib/)와 우리 코드(app.jar)로 나눈다. app.jar 가 옆의 lib/ 를 가리켜 `java -jar app.jar` 는 그대로 된다.
RUN java -Djarmode=tools -jar build/libs/backend-*-SNAPSHOT.jar extract --layers --destination /layers --application-filename app.jar

# 클래스 보관함(AppCDS) 만들기 — 기동할 때마다 jar 에서 읽고 검사하던 클래스를 미리 펼쳐 둔다(#1222).
# 실행 이미지와 같은 JRE, 같은 경로(/app), 같은 jar 여야 JVM 이 받아들인다. 그래서 아래 FROM 은 실행 스테이지와 같은 줄이다.
# 스프링을 DB 없이 한 번 띄우고 빈을 다 만든 뒤 바로 끝낸다(onRefresh). 값들은 이 단계에서만 쓰는 가짜다.
FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b AS cds
WORKDIR /app
COPY --from=builder /layers/dependencies/ ./
COPY --from=builder /layers/snapshot-dependencies/ ./
COPY --from=builder /layers/application/ ./
RUN DB_PASSWORD=unused JWT_SECRET=class-archive-only-class-archive-only-class-archive-only-00000000 JWT_EXPIRATION_TIME=1000 INTERNAL_API_TOKEN=unused HEALTH_DATA_KEY="$(head -c 32 /dev/zero | base64)" \
    java -XX:ArchiveClassesAtExit=app.jsa -XX:+UseSerialGC -Dspring.context.exit=onRefresh \
      -Dspring.flyway.enabled=false -Dspring.datasource.hikari.initialization-fail-timeout=-1 \
      -Dspring.jpa.database-platform=org.hibernate.dialect.MySQLDialect \
      -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
      -jar app.jar && test -s app.jsa

# 실행 스테이지
FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
# root 로 돌지 않는다(2026-12-11, 보안 점검) — 앱이 뚫려도 컨테이너 안 root 권한·호스트 볼륨 전체 쓰기를 얻지 못하게.
# UID/GID 10001 은 세 이미지(backend·ai-server·admin-web) 공통이다. 쓰기가 필요한 호스트 폴더(피드 사진·기준 영상)는
# infra/host/deploy.sh 가 이 번호로 소유자를 맞춘다 — 번호를 바꾸면 거기도 같이 바꾼다.
RUN groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
# 잘 안 바뀌는 것부터 쌓는다 — 코드만 바뀐 배포는 마지막 층만 새로 받는다.
# app.jar 의 위치와 이름은 배포 전 백업(scripts/backup/pre-migration-backup.sh)이 열어 보므로 바꾸면 거기도 같이 바꾼다.
COPY --from=builder /layers/dependencies/ ./
COPY --from=builder /layers/snapshot-dependencies/ ./
COPY --from=builder /layers/application/ ./
COPY --from=cds /app/app.jsa ./

# 힙 덤프 자리(docker-compose.prod.yml 의 backend_dump) — 새 볼륨은 이 폴더의 소유자와 권한을 그대로 물려받는다.
RUN install -d -m 0700 -o app -g app /var/dump/shadowfit

EXPOSE 8080
EXPOSE 6565

# 컨테이너 인지형 힙 옵션을 compose 에서 주입할 자리 (#570). 고정 ENTRYPOINT 였을 때는
# -XX:MaxRAMPercentage 같은 옵션을 넣을 방법이 없어, mem_limit 을 걸어도 JVM 힙은 그 값을
# 몰랐다. 기본값은 빈 문자열 — compose 가 안 주면 지금까지와 동일하게 동작한다.
ENV JAVA_OPTS=""
USER 10001:10001
ENTRYPOINT ["sh", "-c", "exec java -XX:SharedArchiveFile=app.jsa $JAVA_OPTS -jar app.jar"]
