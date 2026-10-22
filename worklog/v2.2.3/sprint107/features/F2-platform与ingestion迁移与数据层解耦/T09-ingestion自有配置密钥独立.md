# T09：ingestion 自有配置密钥独立

类型：后端 + 工具；负责人：后端/安全（待指派）；状态：**DRAFT**（缺 D12）。
粗估：1–2人日。
需求/设计依据：R12；C23；设计 §8；domain-dts D6。通用约束见 [F2 README §3](README.md#全部-task-的通用约束)；设计见 [解耦设计](../../assets/05-platform与ingestion解耦设计.md)。
输入依赖：T02 的 D12；站点密钥迁移工具现状。输出消费方：T11/T12。

## 目标和范围

ingestion 自有配置（`InfraSettingsCryptoService`）改用独立密钥，按 D6 进程内解密下发，不放环境变量；轮换 platform 侧密钥不影响 ingestion。其他服务共用的密钥不在本任务。

## 技术设计

- **迁移**：双读（新密钥优先，旧密钥只读）→ 重加密 → 去掉旧密钥读取；三步各自可回退。
- **错误路径**：两把密钥都解不开 → 启动失败并给出定位信息，日志不含密钥或明文。
- **复用点**：现有站点密钥迁移机制（`upgrade/v3/site-secrets.sh` 所用方式）。

## Ready 条件

D12 冻结；impact 完成。

## 完成标准与验证

TC54：迁移后 ingestion 正常读取配置；轮换 platform 密钥后 ingestion 不受影响；扫描日志与配置无密钥明文。

## 实际结果

尚未执行。
