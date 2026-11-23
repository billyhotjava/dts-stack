package com.yuzhi.dts.platform.config;

import com.yuzhi.dts.platform.config.JdbcWriteTransactionGuardProperties.Mode;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Wraps the primary platform {@code dataSource} bean with {@link JdbcWriteTransactionGuardDataSource}
 * so non-transactional writes on Hikari's {@code auto-commit=false} connections are detected instead
 * of silently rolled back on pool return.
 */
@Configuration
@EnableConfigurationProperties(JdbcWriteTransactionGuardProperties.class)
public class JdbcWriteTransactionGuardConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcWriteTransactionGuardConfiguration.class);
    private static final String PRIMARY_DATASOURCE_BEAN = "dataSource";

    @Bean
    public static BeanPostProcessor jdbcWriteTransactionGuardBeanPostProcessor(Environment environment) {
        JdbcWriteTransactionGuardProperties properties = Binder.get(environment)
            .bind("dts.platform.jdbc", JdbcWriteTransactionGuardProperties.class)
            .orElseGet(JdbcWriteTransactionGuardProperties::new);

        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (
                    PRIMARY_DATASOURCE_BEAN.equals(beanName) &&
                    bean instanceof DataSource dataSource &&
                    !(bean instanceof JdbcWriteTransactionGuardDataSource)
                ) {
                    Mode mode = properties.getWriteTransactionCheck();
                    if (mode == Mode.OFF) {
                        LOG.info("[jdbc-write-tx-guard] disabled (mode=OFF)");
                        return bean;
                    }
                    LOG.info(
                        "[jdbc-write-tx-guard] enabled on primary dataSource (mode={}, warnDedupSeconds={}, verifyPgTxid={})",
                        mode,
                        properties.getWriteTransactionCheckWarnDedupSeconds(),
                        properties.isWriteTransactionCheckVerifyPgTxid()
                    );
                    return new JdbcWriteTransactionGuardDataSource(
                        dataSource,
                        mode,
                        properties.getWriteTransactionCheckWarnDedupSeconds(),
                        properties.isWriteTransactionCheckVerifyPgTxid()
                    );
                }
                return bean;
            }
        };
    }
}
