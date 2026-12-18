ARG MAVEN_BASE=maven:3.9-eclipse-temurin-21
FROM ${MAVEN_BASE} AS build
WORKDIR /src
COPY pom.xml ./
COPY events-contract/ events-contract/
COPY audit-service/ audit-service/
COPY rates-service/ rates-service/
COPY exchange-service/ exchange-service/
COPY gateway-service/ gateway-service/
COPY contracts/ contracts/
ARG MAVEN_FLAGS=""
RUN mvn -B -ntp -DskipTests $MAVEN_FLAGS package

FROM maven:3.9-eclipse-temurin-21 AS offline-maven
COPY --from=build /root/.m2/repository /root/.m2/repository

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
RUN mkdir /logs && chown 10001:10001 /logs
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/app.jar"]

FROM runtime AS gateway-service
COPY --from=build /src/gateway-service/target/*.jar /app/app.jar

FROM runtime AS exchange-service
COPY --from=build /src/exchange-service/target/*.jar /app/app.jar

FROM runtime AS rates-service
COPY --from=build /src/rates-service/target/*.jar /app/app.jar

FROM runtime AS audit-service
COPY --from=build /src/audit-service/target/*.jar /app/app.jar
