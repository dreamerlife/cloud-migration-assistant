FROM eclipse-temurin:21-jre
WORKDIR /app
COPY cma-app/target/cma-app-*.jar app.jar
COPY node-dist/ /app/node-dist/
EXPOSE 8080 9090
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","app.jar"]
