FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

COPY gradlew build.gradle settings.gradle ./
COPY gradle ./gradle
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
COPY src ./src
RUN ./gradlew --no-daemon bootJar
RUN cp build/libs/*-SNAPSHOT.jar /workspace/app.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /workspace/app.jar ./app.jar

ENV SERVER_ADDRESS=0.0.0.0
EXPOSE 10000
CMD ["sh", "-c", "exec java -jar /app/app.jar --server.port=${PORT:-10000}"]
