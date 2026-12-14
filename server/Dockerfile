FROM eclipse-temurin:21-jre
WORKDIR /app
COPY cma-app/target/cma-app-*.jar app.jar
EXPOSE 8080 9090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","app.jar"]
