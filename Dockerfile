FROM maven:3.9.9-eclipse-temurin-21 AS build

WORKDIR /workspace

# Dependencias em camada propria: so baixa de novo quando o pom muda
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src

RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine AS runtime

# ffmpeg da Alpine (F5-a); /trabalho e a area de trabalho dos jobs (emptyDir no EKS)
RUN apk add --no-cache ffmpeg \
    && addgroup -S -g 10001 fiapx \
    && adduser -S -D -H -u 10001 -G fiapx fiapx \
    && mkdir /trabalho \
    && chown 10001:10001 /trabalho

WORKDIR /app

COPY --from=build --chown=10001:10001 /workspace/target/*.jar app.jar

USER 10001:10001

EXPOSE 8080

# Vale para o docker local; no EKS quem decide sao as probes do deployment
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]
