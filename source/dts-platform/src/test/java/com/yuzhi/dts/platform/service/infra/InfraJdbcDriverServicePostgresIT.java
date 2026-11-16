package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraJdbcDriver;
import com.yuzhi.dts.platform.repository.infra.InfraJdbcDriverRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.infra.dto.InfraJdbcDriverDto;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class InfraJdbcDriverServicePostgresIT {

    private static final String DRIVER_FILE = "hive-jdbc-4.2.0-standalone.jar";
    private static final String DRIVER_CLASS = "org.apache.hive.jdbc.HiveDriver";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("jdbc_driver_registration_it");

    private static DriverManagerDataSource dataSource;

    @TempDir
    Path driversDir;

    private LocalContainerEntityManagerFactoryBean factory;
    private InfraJdbcDriverRepository repository;
    private TransactionTemplate transaction;

    @BeforeAll
    static void migrateDriverTable() throws Exception {
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        try (var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(
                "config/liquibase/changelog/20260131_01_infra_jdbc_driver.xml",
                new ClassLoaderResourceAccessor(),
                database
            )) {
                liquibase.setChangeLogParameter("uuidType", "uuid");
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    @BeforeEach
    void setUp() {
        new JdbcTemplate(dataSource).execute("truncate table infra_jdbc_driver");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setPackagesToScan(InfraJdbcDriver.class.getPackageName());
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.jdbc.batch_size", "25"));
        factory.afterPropertiesSet();
        var entityManagerFactory = factory.getObject();
        transaction = new TransactionTemplate(new JpaTransactionManager(entityManagerFactory));
        transaction.setTimeout(20);
        var entityManager = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
        repository = new JpaRepositoryFactory(entityManager).getRepository(InfraJdbcDriverRepository.class);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (factory != null) factory.destroy();
    }

    @Test
    void concurrentFirstScansKeepBothCallerTransactionsUsable() throws Exception {
        writeDriver(DRIVER_FILE);
        writeDriver("postgresql-42.7.9.jar");
        var snapshotsReady = new CountDownLatch(2);
        var reads = new AtomicInteger();
        var concurrentRepository = mock(InfraJdbcDriverRepository.class, delegatesTo(repository));
        doAnswer(invocation -> {
            List<InfraJdbcDriver> snapshot = repository.findAll();
            if (reads.incrementAndGet() <= 2) {
                assertThat(snapshot).isEmpty();
                snapshotsReady.countDown();
                if (!snapshotsReady.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("snapshot timeout");
            }
            return snapshot;
        }).when(concurrentRepository).findAll();
        var service = service(concurrentRepository);
        var executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<InfraJdbcDriverDto>>> requests = List.of(
                executor.submit(() -> transaction.execute(status -> service.listDrivers())),
                executor.submit(() -> transaction.execute(status -> service.listDrivers()))
            );
            var first = requests.get(0).get(30, TimeUnit.SECONDS);
            var second = requests.get(1).get(30, TimeUnit.SECONDS);
            assertThat(first).extracting(InfraJdbcDriverDto::fileName).containsExactly(DRIVER_FILE, "postgresql-42.7.9.jar");
            assertThat(second).extracting(InfraJdbcDriverDto::id).containsExactlyElementsOf(
                first.stream().map(InfraJdbcDriverDto::id).toList()
            );
            assertThat(new JdbcTemplate(dataSource).queryForObject("select count(*) from infra_jdbc_driver", Long.class))
                .isEqualTo(2L);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void repeatedScansPreserveAdministratorMetadataAndAudit() throws Exception {
        writeDriver(DRIVER_FILE);
        Instant createdAt = Instant.parse("2026-01-31T00:00:00Z");
        var existing = new InfraJdbcDriver();
        existing.setFileName(DRIVER_FILE);
        existing.setFilePath(driversDir.resolve(DRIVER_FILE).toString());
        existing.setDriverClass("com.customer.CustomHiveDriver");
        existing.setVersion("admin-pinned");
        existing.setJdkSpec("17");
        existing.setCreatedBy("driver-admin");
        existing.setLastModifiedBy("driver-admin");
        existing.setCreatedDate(createdAt);
        existing.setLastModifiedDate(createdAt);
        var id = transaction.execute(status -> repository.save(existing).getId());

        transaction.executeWithoutResult(status -> service(repository).listDrivers());
        transaction.executeWithoutResult(status -> service(repository).listDrivers());

        var retained = transaction.execute(status -> repository.findById(id).orElseThrow());
        assertThat(retained.getDriverClass()).isEqualTo("com.customer.CustomHiveDriver");
        assertThat(retained.getVersion()).isEqualTo("admin-pinned");
        assertThat(retained.getJdkSpec()).isEqualTo("17");
        assertThat(retained.getCreatedBy()).isEqualTo("driver-admin");
        assertThat(retained.getLastModifiedBy()).isEqualTo("driver-admin");
        assertThat(retained.getCreatedDate()).isEqualTo(createdAt);
        assertThat(retained.getLastModifiedDate()).isEqualTo(createdAt);
    }

    @ParameterizedTest
    @ValueSource(strings = { "driver-admin", "" })
    void newDriversKeepMetadataAndAuditDefaults(String actor) throws Exception {
        writeDriver(DRIVER_FILE);
        if (!actor.isEmpty()) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        }

        var drivers = transaction.execute(status -> service(repository).listDrivers());
        var registered = transaction.execute(status -> repository.findById(drivers.get(0).id()).orElseThrow());

        assertThat(registered.getDriverClass()).isEqualTo(DRIVER_CLASS);
        assertThat(registered.getVersion()).isEqualTo("4.2.0");
        assertThat(registered.getJdkSpec()).isEqualTo("21");
        assertThat(registered.getCreatedBy()).isEqualTo(actor.isEmpty() ? "system" : actor);
        assertThat(registered.getLastModifiedBy()).isEqualTo(registered.getCreatedBy());
        assertThat(registered.getCreatedDate()).isNotNull();
        assertThat(registered.getLastModifiedDate()).isNotNull();
    }

    private InfraJdbcDriverService service(InfraJdbcDriverRepository driverRepository) {
        var service = new InfraJdbcDriverService(driverRepository, mock(InfraDataSourceRepository.class), new ObjectMapper());
        ReflectionTestUtils.setField(service, "driversDir", driversDir.toString());
        return service;
    }

    private void writeDriver(String fileName) throws Exception {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, "4.2.0");
        manifest.getMainAttributes().putValue("Build-Jdk-Spec", "21");
        try (var jar = new JarOutputStream(Files.newOutputStream(driversDir.resolve(fileName)), manifest)) {
            jar.putNextEntry(new JarEntry("META-INF/services/java.sql.Driver"));
            jar.write((DRIVER_CLASS + "\n").getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
    }
}
