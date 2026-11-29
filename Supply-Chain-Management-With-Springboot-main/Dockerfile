# syntax=docker/dockerfile:1.6
# One Dockerfile for every Spring Boot service:
#   docker build --build-arg MODULE=order-service -t scm/order-service .
FROM maven:3.9.6-eclipse-temurin-17 AS build
ARG MODULE
WORKDIR /workspace
COPY pom.xml .
COPY scm-common scm-common
COPY ${MODULE} ${MODULE}
# Build only the shared library and the requested module (the parent lists all modules,
# so install the parent POM non-recursively first).
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -N install && \
    mvn -B -q -f scm-common/pom.xml install -DskipTests && \
    mvn -B -q -f ${MODULE}/pom.xml package -DskipTests && \
    cp ${MODULE}/target/${MODULE}-0.0.1-SNAPSHOT.jar /workspace/app.jar

FROM eclipse-temurin:17-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 1001 scm
WORKDIR /app
COPY --from=build /workspace/app.jar app.jar
USER scm
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
