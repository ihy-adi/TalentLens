# syntax=docker/dockerfile:1
# One image recipe for every service: docker build --build-arg MODULE=ats-service .

FROM eclipse-temurin:21-jdk AS build
ARG MODULE
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY common common
COPY api-gateway api-gateway
COPY ats-service ats-service
COPY resume-service resume-service
COPY matching-service matching-service
COPY evaluation-service evaluation-service
# Locked: Compose builds all images at once, and they would use each other's half-finished downloads.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    test -n "$MODULE" && \
    ./mvnw -B -q -pl "$MODULE" -am package -DskipTests -DskipITs && \
    cp "$MODULE"/target/"$MODULE"-*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home app
WORKDIR /app
COPY --from=build /workspace/app.jar app.jar
USER app
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
