# 多阶段构建：Gradle 编译 -> JRE 运行
FROM gradle:8.11-jdk21 AS build
WORKDIR /src
COPY . .
RUN gradle --no-daemon installDist -x test

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/build/install/heating-sync-server /app
ENV PORT=8080 \
    DB_PATH=/data/sync.db \
    EXPORT_DIR=/data
EXPOSE 8080
VOLUME ["/data"]
ENTRYPOINT ["/app/bin/heating-sync-server"]
