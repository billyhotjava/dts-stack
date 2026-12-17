# 服务器时钟与站点证书修复计划

发现：172.10.2.103 时钟比可信 UTC 快约 28,780 秒（约 8 小时），chrony 未同步且没有有效时间源。证书的 notBefore 为 2026-12-17 16:06:12 UTC，实际 UTC 仍约 08:xx；显式信任站点 CA 后仍得到 certificate is not yet valid。

已在服务器 /var/tmp/dts-before-clock-fix-af948b678-20261217 备份当前证书及私钥、站点 .env、PostgreSQL 全库；目录 700、文件 600，私钥和数据库备份不拷出服务器。

拟执行：

1. 将系统时钟按可信 UTC 校准，并写入 UTC RTC；保留现有 NTP 配置，另记录 NTP 仍待有效时间源。
2. 将本次初始化生成的证书文件移至备份目录，保留原始证书脚本，使用正式 services/certs/gen-certs.sh 为 dts.local 重发 CA、服务器证书和 truststore。
3. 通过 /data/dts-stack 的原始 Compose 配置重启当前运行的服务，使证书缓存及依赖连接重新加载；保留数据库与所有持久化数据，不重跑 init 或迁移作业。
4. 重新检查全部镜像 ID、容器健康、证书生效时间、HTTPS 与页面登录。

这会调整整机时间并短暂重启新部署服务，需要单独得到用户确认后执行。当前首次 init 已成功，校时尚未执行。
