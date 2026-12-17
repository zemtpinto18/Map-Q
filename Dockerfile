# Compila o MAP-Q e gera uma imagem com os jars de todos os nós da vista física do M2.
# Cada serviço do docker-compose arranca o jar do seu nó (rececao.jar, web.jar, validacao.jar, ...).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
COPY exemplos ./exemplos
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/lib /app/lib
COPY --from=build /src/target/mapq.jar /app/mapq.jar
COPY --from=build /src/target/mapq-rececao.jar /app/rececao.jar
COPY --from=build /src/target/mapq-web.jar /app/web.jar
COPY --from=build /src/target/mapq-validacao.jar /app/validacao.jar
COPY --from=build /src/target/mapq-publicacao.jar /app/publicacao.jar
COPY --from=build /src/target/mapq-alertas.jar /app/alertas.jar
COPY --from=build /src/target/mapq-ckan-simulado.jar /app/ckan-simulado.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar"]
CMD ["/app/mapq.jar"]
