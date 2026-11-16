# JDBC分层超时代码（2026-11-16）

归属F2/S4/T02。本轮用户要求只基本编译，不新增或执行测试；不将默认超时当作现场容量验收结果。

## 默认值与覆盖

JdbcMetadataService.openConnection在已合并用户jdbcProperties后调用JdbcConnectionTimeouts，只为未显式配置的已支持参数加默认值，不修改DriverManager/JVM全局超时或驱动加载框架。

| 驱动URL | 连接/登录 | socket读取 |
| --- | --- | --- |
| jdbc:postgresql | connectTimeout=10秒、loginTimeout=15秒 | socketTimeout=60秒 |
| jdbc:mysql | connectTimeout=10000毫秒 | socketTimeout=60000毫秒 |
| jdbc:sqlserver | loginTimeout=10秒 | socketTimeout=60000毫秒 |
| jdbc:oracle:thin | oracle.net.CONNECT_TIMEOUT=10000毫秒、OUTBOUND_CONNECT_TIMEOUT=10秒 | oracle.jdbc.ReadTimeout=60000毫秒 |
| jdbc:dm | connectTimeout=5000毫秒 | socketTimeout=60000毫秒 |

URL或Properties中已有参数（含显式0）优先；Oracle描述符/URL中的CONNECT_TIMEOUT、TRANSPORT_CONNECT_TIMEOUT也参与判断。未识别URL不套用猜测参数。参数值不进入新日志。现有驱动类加载、context ClassLoader恢复与连接释放方式保留。

冻结数据库水位的MAX查询在执行前设置Statement.setQueryTimeout，默认60秒；显式queryTimeout从Properties或URL读取，统一按JDBC Statement的秒单位，显式0保留。ResultSet、Statement和Connection分别由try-with-resources释放，失败不变成空水位。DatabaseMetaData内部SQL没有可直接取得的Statement，本轮由连接socket读取预算约束，不声称已为驱动内部查询设置总执行预算。

## 参数依据

核对官方资料中的名称、单位和零值意义：[pgJDBC](https://jdbc.postgresql.org/documentation/use/)、[MySQL Connector/J](https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-networking.html)、[Microsoft JDBC](https://learn.microsoft.com/en-us/sql/connect/jdbc/setting-the-connection-properties)、[OracleConnection](https://docs.oracle.com/en/database/oracle/oracle-database/21/jajdb/oracle/jdbc/OracleConnection.html)、[达梦JDBC](https://eco.dameng.com/document/dm/zh-cn/pm/jdbc-rogramming-guide.html)。Oracle CONNECT_TIMEOUT在URL无单位时为秒，在Properties中无单位时为毫秒，代码按Properties语义设置。

## 检查与限制

Java21正式Maven入口 -Dmaven.test.skip=true compile通过。GitNexus预影响：JdbcMetadataService为HIGH（14个直接上游，包括增量同步、Addax配置、原子替换和模型写入校验）；水位MAX方法为LOW，直接上游prepareReadSnapshot。未借此次超时变更重写调用链或添加重试/驱动缓存框架。

现场实际驱动JAR版本、DNS/握手/认证/网络黑洞、慢查询、游标读取、驱动取消与资源回收均未运行验证。默认值是代码保护策略，待实际画像调整；用户显式0仍可能允许无限等待。正式构建/交付、容器部署、QA、浏览器及现场/业务验收NOT_RUN。
