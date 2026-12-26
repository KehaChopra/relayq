FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -q -B dependency:go-offline
COPY src src
RUN ./mvnw -q -B package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system relayq
USER relayq
COPY --from=build /src/target/relayq.jar /app/relayq.jar
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/relayq.jar"]
