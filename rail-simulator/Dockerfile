FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY payment-service/pom.xml payment-service/pom.xml
COPY rail-simulator/pom.xml rail-simulator/pom.xml
COPY rail-simulator/src rail-simulator/src
RUN mvn -q -pl rail-simulator -am package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/rail-simulator/target/rail-simulator-*.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]

