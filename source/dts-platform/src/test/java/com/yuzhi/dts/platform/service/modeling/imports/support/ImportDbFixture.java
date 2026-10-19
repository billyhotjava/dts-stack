package com.yuzhi.dts.platform.service.modeling.imports.support;

import java.sql.Connection;
import java.util.UUID;
import javax.sql.DataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/** Each integration test uses an isolated schema in the explicitly supplied ephemeral test database. */
public final class ImportDbFixture implements AutoCloseable {
    public final String schema = "s106_" + UUID.randomUUID().toString().replace("-", "");
    public final JdbcTemplate jdbc;
    public final DataSource source;
    private final JdbcTemplate administrator;

    public ImportDbFixture() {
        String url = System.getProperty("jobs.db.url");
        String user = System.getProperty("jobs.db.user", "postgres");
        String password = System.getProperty("jobs.db.password", "");
        administrator = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        administrator.execute("create schema " + schema);
        source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(source);
    }
    public void migrate(String file) throws Exception {
        try (Connection connection = source.getConnection();
            Liquibase liquibase = new Liquibase("config/liquibase/changelog/" + file, new ClassLoaderResourceAccessor(), new JdbcConnection(connection))) {
            liquibase.update(new Contexts(), new LabelExpression());
        }
    }
    public void rollback(String file, int changes) throws Exception {
        try (Connection connection = source.getConnection();
            Liquibase liquibase = new Liquibase("config/liquibase/changelog/" + file, new ClassLoaderResourceAccessor(), new JdbcConnection(connection))) {
            liquibase.rollback(changes, new Contexts(), new LabelExpression());
        }
    }
    @SuppressWarnings("unchecked")
    public <T> T transactional(T target) {
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(source), new AnnotationTransactionAttributeSource()));
        return (T) factory.getProxy();
    }
    public void jobs() throws Exception {
        jdbc.execute("create table modeling_model_spec_import_apply_attempt (id uuid primary key)");
        migrate("20261018_05_model_import_preview_job.xml");
        migrate("20261019_04_model_import_durable_job_inputs.xml");
    }
    public void close() { administrator.execute("drop schema " + schema + " cascade"); }
}
