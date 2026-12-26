# Third-party components

The [MIT license](LICENSE) covers original RagDiff code and documentation.
Third-party components retain their own licenses and notices.

The executable JAR contains dependency JARs under `BOOT-INF/lib/`.
The filenames identify the shipped versions. Inspect the individual JARs
for their license files, notices and Maven metadata. To list the dependency
tree for a source checkout, run `sh mvnw dependency:tree -Dscope=runtime`.

| Component | Upstream information |
| --- | --- |
| Spring Boot and Spring Framework | [Spring projects](https://github.com/spring-projects/spring-boot) |
| MySQL Connector/J 9.7.0 | [Source](https://github.com/mysql/mysql-connector-j/tree/9.7.0) · [License and exceptions](https://github.com/mysql/mysql-connector-j/blob/9.7.0/LICENSE) |
| Lettuce | [Redis client](https://github.com/redis/lettuce) |
| HikariCP | [Connection pool](https://github.com/brettwooldridge/HikariCP) |
| Auth0 Java JWT | [Java JWT](https://github.com/auth0/java-jwt) |
| Apache PDFBox | [PDFBox](https://pdfbox.apache.org/) |
| springdoc and Swagger UI | [springdoc](https://github.com/springdoc/springdoc-openapi) · [Swagger UI](https://github.com/swagger-api/swagger-ui) |

The Apache Maven Wrapper scripts retain their Apache License 2.0 headers.
Docker Compose pulls Eclipse Temurin, MySQL and Redis images separately.
Demo fixtures use simulated data. No model weights or service credentials
are distributed with RagDiff.
