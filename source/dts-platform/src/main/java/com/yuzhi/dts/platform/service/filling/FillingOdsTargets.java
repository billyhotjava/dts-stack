package com.yuzhi.dts.platform.service.filling;

import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import com.yuzhi.dts.platform.service.modeling.OdsManagedTargetPolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class FillingOdsTargets {
    private final JdbcTemplate local;

    @PersistenceContext private EntityManager entityManager;
    @Autowired private InfraDataSourceRepository sources;
    @Autowired private InfraSecretService secrets;
    @Autowired private DbtTargetConnectionFactory connections;
    @Autowired private OdsManagedTargetPolicy policy;

    public FillingOdsTargets(JdbcTemplate local) {
        this.local = local;
    }

    public record Source(UUID id, String name) {}

    public List<Source> sources() {
        return sources.findByStatusIgnoreCase("ACTIVE").stream()
            .filter(this::eligible).filter(this::inScope)
            .map(source -> new Source(source.getId(), source.getName())).toList();
    }

    private boolean eligible(InfraDataSource source) {
        return "ACTIVE".equalsIgnoreCase(source.getStatus()) && source.getJdbcUrl() != null &&
            source.getJdbcUrl().startsWith("jdbc:postgresql:") && StringUtils.hasText(source.getSecureKeyVersion()) &&
            !"PLAINTEXT".equalsIgnoreCase(source.getSecureKeyVersion());
    }

    private boolean inScope(InfraDataSource source) {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) ||
            !StringUtils.hasText(source.getOwnerDept()) ||
            DepartmentUtils.matches(source.getOwnerDept(), SecurityUtils.getCurrentUserDept().orElse(null));
    }

    private InfraDataSource resolve(UUID id) {
        var source = sources.findById(id).filter(this::eligible)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "目标数据源不可用，请检查启用状态和加密凭据"));
        if (!inScope(source)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权使用该填报数据源");
        return source;
    }

    void checkAccess(UUID id) {
        if (id != null) resolve(id);
    }

    public List<String> schemas(UUID id) {
        return withDatabase(id, jdbc -> jdbc.queryForList("""
            select nspname from pg_namespace
            where nspname ~ '^ods(_[a-z0-9_]+)?$' and has_schema_privilege(oid,'USAGE')
            order by nspname
            """, String.class));
    }

    public List<String> tables(UUID id, String schema) {
        FillingOdsTable.requireSchema(schema);
        return withDatabase(id, jdbc -> jdbc.queryForList("""
            select c.relname from pg_class c join pg_namespace n on n.oid=c.relnamespace
            where n.nspname=? and c.relkind in ('r','p') and not c.relispartition
              and c.relname ~ '^[a-z_][a-z0-9_]*$' and has_table_privilege(c.oid,'INSERT')
              and has_schema_privilege(n.oid,'USAGE')
            order by c.relname
            """, String.class, schema));
    }

    public List<FillingOdsTable.Column> columns(UUID id, String schema, String table) {
        return withDatabase(id, jdbc -> new FillingOdsTable(jdbc, schema, table).existingColumns());
    }

    void write(UUID id, String schema, String table, boolean existing, Consumer<FillingOdsTable> action) {
        if (id == null) {
            action.accept(new FillingOdsTable(local, schema, table));
            return;
        }
        // Validate local form/submission changes before committing the independent warehouse transaction.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                entityManager.flush();
                withDatabase(id, jdbc -> {
                    var key = new OdsManagedTargetPolicy.Target(jdbc.queryForObject("select current_database()", String.class), schema, table);
                    var decision = policy.inspect(new OdsManagedTargetPolicy.Request(id, List.of(key)));
                    if (!decision.ingestionAllowed() || (!existing && !decision.structureMutationAllowed())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "目标表由模型管理，不能用于此填报操作");
                    }
                    action.accept(new FillingOdsTable(jdbc, schema, table));
                    return null;
                });
            }
        });
    }

    private <T> T withDatabase(UUID id, Function<JdbcTemplate, T> operation) {
        if (id == null) return operation.apply(local);
        var source = resolve(id);
        Object password = secrets.readSecrets(source).get("password");
        if (!(password instanceof String secret) || secret.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标数据源凭据不可用");
        }
        var target = new DbtTargetConnectionFactory.TargetWarehouse(id, null, null, source.getType(),
            source.getJdbcUrl(), source.getUsername(), secret);
        try (Connection connection = connections.open(target)) {
            connection.setAutoCommit(false);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.setQueryTimeout(60);
            try {
                T result = operation.apply(jdbc);
                connection.commit();
                return result;
            } catch (RuntimeException | SQLException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法完成目标数据源操作，请检查连接和写入权限", ex);
        }
    }
}
