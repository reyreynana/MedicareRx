FROM eclipse-temurin:21-jdk
WORKDIR /app
COPY . .
RUN javac -d bin src/model/*.java src/security/*.java src/pharmacy/*.java src/server/*.java
EXPOSE 8000
CMD ["java", "-cp", "bin", "VaultServer", "8000"]
