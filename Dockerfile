FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --chown=10001:10001 target/ragdiff.jar /app/ragdiff.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=65","-jar","/app/ragdiff.jar","--server.address=0.0.0.0"]
