window.DTS_INTEGRATION_DATA = {
  views: {
    overview: ['接入概览','/foundation/data-sources','AccessWorkspace.tsx'],
    database: ['数据库接入','/foundation/data-sources/database','AccessWorkspace.tsx'],
    api: ['API 接入','/foundation/data-sources/api','AccessWorkspace.tsx'],
    file: ['离线文件接入','/foundation/data-sources/files','AccessWorkspace.tsx'],
    defaults: ['默认配置','/foundation/data-sources/defaults','AccessDefaultsPage.tsx'],
    connections: ['连接管理','/foundation/connections','ConnectionProfilesPage.tsx'],
    connectors: ['连接器目录','/foundation/connectors','../ConnectorRegistryPage.tsx'],
    drivers: ['JDBC 驱动库','/foundation/jdbc-drivers','../JdbcDriversPage.tsx']
  },
  connections: [
    {id:'pg',name:'项目财务台账库',kind:'database',connector:'postgresql',type:'POSTGRESQL',endpoint:'jdbc:postgresql://192.0.2.10:5432/demo',username:'demo_reader',dept:'项目管理部',status:'未验证',verified:'—',hasSecrets:true,description:'本地连接配置示例'},
    {id:'api',name:'示例 API 连接',kind:'api',connector:'http',type:'API',endpoint:'https://example.invalid',dept:'项目管理部',status:'未验证',verified:'—',auth:'none',description:'本地 API 连接示例'},
    {id:'file',name:'示例文件连接',kind:'file',connector:'file',type:'FILE',endpoint:'—',dept:'项目管理部',status:'未验证',verified:'—',description:'本地文件连接示例'},
    {id:'lake',name:'示例默认数据湖',kind:'database',connector:'postgresql',type:'POSTGRESQL',endpoint:'jdbc:postgresql://192.0.2.20:5432/lake',username:'demo_writer',dept:'项目管理部',status:'未验证',verified:'—',managed:true,description:'系统管理的默认数据湖示例'},
    {id:'dm',name:'示例达梦业务库',kind:'database',connector:'dameng',type:'DAMENG',endpoint:'jdbc:dm://192.0.2.11:5236',username:'demo_reader',dept:'项目管理部',status:'未验证',verified:'—'},
    {id:'oracle',name:'示例 Oracle 业务库',kind:'database',connector:'oracle',type:'ORACLE',endpoint:'jdbc:oracle:thin:@192.0.2.12:1521:demo',username:'demo_reader',dept:'项目管理部',status:'未验证',verified:'—'},
    {id:'mysql',name:'示例 MySQL 业务库',kind:'database',connector:'mysql',type:'MYSQL',endpoint:'jdbc:mysql://192.0.2.13:3306/demo',username:'demo_reader',dept:'项目管理部',status:'未验证',verified:'—'}
  ],
  connectors: [
    {id:'postgresql',name:'PostgreSQL',category:'数据库',type:'POSTGRESQL',engine:'Addax',capability:'全量 / 增量',driver:'内置',enabled:true,driverClass:'org.postgresql.Driver',required:'JDBC URL、用户名、密码'},
    {id:'mysql',name:'MySQL',category:'数据库',type:'MYSQL',engine:'Addax',capability:'全量 / 增量',driver:'内置',enabled:true,driverClass:'com.mysql.cj.jdbc.Driver',required:'JDBC URL、用户名、密码'},
    {id:'oracle',name:'Oracle',category:'数据库',type:'ORACLE',engine:'Addax',capability:'全量 / 增量',driver:'需自备',enabled:true,driverClass:'oracle.jdbc.OracleDriver',required:'JDBC URL、用户名、密码'},
    {id:'dameng',name:'达梦',category:'数据库',type:'DAMENG',engine:'Addax',capability:'全量 / 增量',driver:'需自备',enabled:true,driverClass:'dm.jdbc.driver.DmDriver',required:'JDBC URL、用户名、密码'},
    {id:'http',name:'HTTP API',category:'API',type:'API',engine:'Addax',capability:'HTTP 资源采集',driver:'无需 JDBC',enabled:true,required:'API Base URL、鉴权方式'},
    {id:'file',name:'离线文件',category:'文件',type:'FILE',engine:'Addax',capability:'CSV / Excel',driver:'无需 JDBC',enabled:true,required:'文件及密级'},
    {id:'sqlserver',name:'SQL Server（缺驱动示例）',category:'数据库',type:'SQLSERVER',engine:'Addax',capability:'全量 / 增量',driver:'缺失',enabled:true,driverClass:'com.microsoft.sqlserver.jdbc.SQLServerDriver',required:'JDBC URL、用户名、密码'}
  ],
  drivers: [
    {id:'driver-pg',file:'postgresql-example.jar',driverClass:'org.postgresql.Driver',version:'示例版本',jdk:'8 / 11 / 17',path:'services/dts-platform/drivers/postgresql-example.jar',status:'未校验',missing:false},
    {id:'driver-missing',file:'missing-example.jar',driverClass:'demo.MissingDriver',version:'示例版本',jdk:'11',path:'services/dts-platform/drivers/missing-example.jar',status:'缺失',missing:true}
  ],
  authProviders: [['none','无需认证','无凭据',0,0],['basic','Basic','用户名与密码',2,1],['bearer','Bearer Token','令牌',1,1]],
  tasks: []
};
// Explicit fixtures for pagination and status review; no customer records or execution claims.
(function(d){
  ['database','api','file','database','api','file','database','api','file','database','api','file'].forEach(function(kind,i){
    d.tasks.push({id:'DEMO_TASK_'+(i+1),name:i===0?'项目财务付款台账接入':'示例'+({database:'数据库',api:'API',file:'文件'}[kind])+'接入 '+(i+1),kind:kind,source:kind==='database'?'pg':kind,resource:kind==='api'?'/example/project-payments':kind==='file'?'project-payments.csv':'public.project_payment',sync:kind==='file'?'全量同步':i%2?'全量同步':'增量同步',lifecycle:['活跃','草稿','暂停','已删除'][i%4],health:['健康','未评估','需关注','未评估'][i%4],healthReason:'固定状态示例，未检查真实环境',last:i%4===0?'2026-11-11 09:00':'—',run:i%4===0?'成功（示例）':'尚未运行',owner:'示例负责人',classification:'内部',target:'public.ods_project_payment',schedule:'手动触发',revision:1,description:'静态评审示例；通过评审服务打开时，在当前浏览器会话保留修改'});
  });
}(window.DTS_INTEGRATION_DATA));

window.DTS_SESSION.attach('integration',window.DTS_INTEGRATION_DATA);
