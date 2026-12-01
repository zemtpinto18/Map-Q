# Compila o MAP-Q e gera uma imagem que pode fazer de qualquer nó (MAPQ_NO=rececao, validacao, ...)
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/mapq.jar /app/mapq.jar
COPY --from=build /src/target/lib /app/lib
ENV MAPQ_NO=todos
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/mapq.jar"]
