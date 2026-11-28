# syntax=docker/dockerfile:1
#
# One Dockerfile for every service. Build from the repository root:
#   docker build --build-arg SERVICE=product-service -t ecommerce/product-service .
# docker-compose.yml does this for all services.

# ---- build: compile one module of the Maven reactor ---------------------------------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src

# Maven wrapper + all POMs first: the reactor needs every module's POM to resolve the build.
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY eureka-server/pom.xml eureka-server/
COPY api-gateway/pom.xml api-gateway/
COPY auth-service/pom.xml auth-service/
COPY product-service/pom.xml product-service/
COPY inventory-service/pom.xml inventory-service/
COPY cart-service/pom.xml cart-service/
COPY order-service/pom.xml order-service/
# A Windows checkout may have CRLF line endings, which break the shell script.
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw

ARG SERVICE
RUN test -n "$SERVICE" || (echo "Build with --build-arg SERVICE=<module>" && false)
COPY ${SERVICE}/src ${SERVICE}/src

# The Maven repository lives in a BuildKit cache, so dependencies are downloaded once for all images.
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -q -pl ${SERVICE} -am package -DskipTests \
 && cp ${SERVICE}/target/${SERVICE}-*.jar /app.jar

# Split the fat jar into layers (dependencies change rarely, application code often).
RUN java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /extracted

# ---- runtime: JRE only, non-root -----------------------------------------------------------
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S app && adduser -S -G app app
WORKDIR /app

COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./

USER app
# Size the heap from the container memory limit instead of the host's RAM.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
