package com.dtrps;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Boots the real app on pgvector, so startup also proves entities build a working schema. */
@SpringBootTest(
    properties = {
      "DB_PASSWORD=provided-by-testcontainers",
      "app.openai.api-key=",
      "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
      "AUTH_RATE_LIMIT_PER_MINUTE=100000",
      "ADMIN_EMAIL=" + IntegrationTestBase.ADMIN_EMAIL,
      "ADMIN_PASSWORD=" + IntegrationTestBase.ADMIN_PASSWORD
    })
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {
  public static final String ADMIN_EMAIL = "admin@dtrps.test";
  public static final String ADMIN_PASSWORD = "TestAdmin123";

  private static final String LOCAL_TEST_URL = System.getenv("DTRPS_TEST_PG_URL");
  private static final PostgreSQLContainer<?> POSTGRES = startDatabase();

  private static PostgreSQLContainer<?> startDatabase() {
    if (LOCAL_TEST_URL != null) {
      if (!LOCAL_TEST_URL.matches("jdbc:postgresql://127\\.0\\.0\\.1:\\d+/dtrps_test_[a-z0-9_]+")) {
        throw new IllegalArgumentException("DTRPS_TEST_PG_URL must designate a disposable local test database");
      }
      return null;
    }
    var container = new PostgreSQLContainer<>(
        DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    container.start();
    return container;
  }

  @DynamicPropertySource
  static void datasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> POSTGRES == null ? LOCAL_TEST_URL : POSTGRES.getJdbcUrl());
    registry.add("spring.datasource.username", () -> POSTGRES == null ? "postgres" : POSTGRES.getUsername());
    registry.add("spring.datasource.password", () -> POSTGRES == null ? "" : POSTGRES.getPassword());
  }
}
