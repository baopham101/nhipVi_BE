FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY . .
RUN chmod +x gradlew && ./gradlew --no-daemon test installDist

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /app/build/install/nhipvi-api/ ./
ENV SERVER_ADDRESS=0.0.0.0
USER 10001
ENTRYPOINT ["/app/bin/nhipvi-api"]
