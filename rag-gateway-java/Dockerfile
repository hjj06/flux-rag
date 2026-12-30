FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY rag-gateway-java/pom.xml ./
COPY rag-gateway-java/.mvn ./.mvn
COPY rag-gateway-java/mvnw ./
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B
COPY rag-gateway-java/src ./src
RUN ./mvnw package -DskipTests -B

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
COPY sample-corpus/ /app/sample-corpus/
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
