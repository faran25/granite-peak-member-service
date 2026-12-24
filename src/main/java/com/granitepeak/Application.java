package com.granitepeak;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {
  public static void main(String[] args) {
    SpringApplication.run(Application.class, args);
  }

  @Bean
  DataSource dataSource() {
    String raw = System.getenv("DATABASE_URL");
    if (raw == null) throw new IllegalStateException("Database configuration required");
    URI uri = URI.create(raw);
    String[] credentials = uri.getRawUserInfo().split(":", 2);
    HikariConfig c = new HikariConfig();
    String query = uri.getRawQuery();
    query =
        query == null
            ? "sslmode=verify-full"
            : query.replaceAll("sslmode=(require|prefer|verify-ca)", "sslmode=verify-full");
    c.setJdbcUrl(
        "jdbc:postgresql://"
            + uri.getHost()
            + ":"
            + (uri.getPort() < 0 ? 5432 : uri.getPort())
            + uri.getPath()
            + "?"
            + query
            + "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&reWriteBatchedInserts=true&prepareThreshold=0&connectTimeout=5&socketTimeout=20&ApplicationName=granite-java");
    c.setUsername(URLDecoder.decode(credentials[0], StandardCharsets.UTF_8));
    c.setPassword(URLDecoder.decode(credentials[1], StandardCharsets.UTF_8));
    c.setMaximumPoolSize(4);
    c.setMinimumIdle(0);
    c.setConnectionTimeout(6000);
    c.setInitializationFailTimeout(-1);
    return new HikariDataSource(c);
  }
}
