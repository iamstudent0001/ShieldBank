FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY src src
RUN mkdir out && javac -d out src/ShieldBank/*.java

FROM eclipse-temurin:21-jre
WORKDIR /app
# SQLite JDBC driver (pure JAR, works on any OS the JVM runs on).
# slf4j-api/slf4j-nop are required too: without them the driver's static
# init throws NoClassDefFoundError and DriverManager silently reports
# "No suitable driver found" instead of the real cause.
ADD https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/3.45.3.0/sqlite-jdbc-3.45.3.0.jar /app/lib/sqlite-jdbc.jar
ADD https://repo1.maven.org/maven2/org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar /app/lib/slf4j-api.jar
ADD https://repo1.maven.org/maven2/org/slf4j/slf4j-nop/1.7.36/slf4j-nop-1.7.36.jar /app/lib/slf4j-nop.jar
COPY --from=build /app/out /app/out
COPY web web
ENV HOST=0.0.0.0
EXPOSE 8080
CMD ["java", "-cp", "out:lib/sqlite-jdbc.jar:lib/slf4j-api.jar:lib/slf4j-nop.jar", "ShieldBank.Main"]
