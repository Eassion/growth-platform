# 真实中间件运行手册

需要 Java 17、MySQL 8、Redis 5 及以上、RabbitMQ 和 ZooKeeper。使用独立测试实例和独立队列命名空间，避免连接共享业务数据。应用在启动时建表，账号需要在指定库拥有建表、索引、外键及读写权限。

## 数据库初始化

使用空库或与当前建表脚本一致的库。启动时自动建表，不迁移已有表或历史数据。演示模式仅在行为配置表为空时加载 [behavior-demo.sql](../growth-app/src/main/resources/db/demo/behavior-demo.sql)。非演示环境按需配置，例如 `INSERT INTO behavior_reward VALUES ('CHECK_IN',20,'DAY',1,true);`。

## 联调测试

在空的测试实例预建三个库，名称与 live 演示库隔离。

```sql
CREATE DATABASE growth_it_0 CHARACTER SET utf8mb4;
CREATE DATABASE growth_it_1 CHARACTER SET utf8mb4;
CREATE DATABASE growth_it_2 CHARACTER SET utf8mb4;
```

在 PowerShell 中设置连接信息。请用测试账号替换示例值。测试用 Curator 启动真实的临时 ZooKeeper 服务，无需另开 ZooKeeper。

```powershell
$env:MYSQL_HOST='127.0.0.1:3306'
$env:MYSQL_USER='growth'
$env:MYSQL_PASSWORD='<mysql-password>'
$env:SPRING_DATA_REDIS_PORT='6379'
$env:SPRING_RABBITMQ_PORT='5672'
$env:SPRING_RABBITMQ_USERNAME='guest'
$env:SPRING_RABBITMQ_PASSWORD='guest'
$env:GROWTH_IT='true'
mvn -s maven-settings.xml -B package
Remove-Item Env:GROWTH_IT
```

如 Redis 要求密码，配置 SPRING_DATA_REDIS_PASSWORD。测试按随机前缀隔离 Redis 和队列，在测试库保留流水，适合一次性实例。确认 Maven 总计 15 项、跳过 0 项。没有设置 GROWTH_IT 时默认执行 14 项并跳过外部集成测试。MySQL 会话使用 UTC+08:00，空白实例无需预装命名时区表。

## 启动 live 演示

另建 growth_0、growth_1 和 growth_2 三个空库。保持上面的连接环境变量。首次演示使用 [demo.sql](../growth-app/src/main/resources/db/demo/demo.sql)，应用只在活动表为空且 GROWTH_DEMO 为 true 时写入示例。生产数据与测试数据请使用不同实例。

仅在首次创建全新活动、库存未售出时，通过 redis-cli 初始化示例活动库存。以下命令对应默认命名空间 growth。建议使用 AOF 持久化和 noeviction，运行中禁止手工重置库存。

```text
SET {growth}:left:102 500 NX
SET {growth}:left:103 10 NX
SET {growth}:left:202 100 NX
SET {growth}:left:302 100 NX
SET {growth}:left:303 50 NX
SET {growth}:left:304 5 NX
```

在 zkCli 中创建动态配置节点。值为单实例每秒许可数，0 代表暂停新抽奖请求。

```text
create /growth ""
create /growth/draw-qps 100
```

```powershell
$env:GROWTH_DEMO='true'
$env:ZK_CONNECT='127.0.0.1:2181'
java -jar growth-app/target/growth-app-2.0.0.jar --spring.profiles.active=live
```

另开终端执行 `./scripts/smoke.ps1`。运行中在 zkCli 使用 `set /growth/draw-qps 0` 暂停，使用 `set /growth/draw-qps 100` 恢复。Guava RateLimiter 允许短时突发，多个实例不共享配额。首次加载前、删除节点后默认关闭。非法数值忽略，短时失联沿用最后一次有效值。

## 消息表升级与运维

新环境自动建表。既有 MySQL 8 用户库若仍有 `outbox.sent`，请先停掉所有旧实例及消费者，备份两个用户库，在 `growth_1` 和 `growth_2` 各执行一次 [upgrade-outbox.sql](../scripts/upgrade-outbox.sql)，然后启动新版本。不要混跑两个版本。脚本按流水或已处理奖品记录识别已消费消息，其余消息重置重试预算后补发。原表没有时间字段，历史行以迁移时间作为归档计时起点。应用启动时创建归档表。旧版 REBATE 和 QUOTA 消息仍可消费。

| 状态 | 含义与后续处理 |
| --- | --- |
| INIT | 等待首次投递或重试，以 retry_at 毫秒时间戳为准 |
| SENDING | 已领取，租约 10 秒，进程中断后自动回收 |
| SENT | RabbitMQ 已接收，超过 60 秒未消费则重新领取 |
| CONSUMED | 消费事务已提交，允许归档。消费者可先于发送确认完成 |
| FAILED | 已隔离，停止自动重试，迟到消息也不会再入账 |

首次投递后最多重试 5 次。发送失败按 10 秒、30 秒、1 分钟、5 分钟、15 分钟退避。消费者异常时拒绝立即重新入队，由数据库任务控制重试。最后一次确认仍缺少消费回执也会隔离。修复故障、核对原订单、流水和发奖状态后，在对应用户库按原事件 ID 单条恢复，保留幂等凭据。

```sql
UPDATE outbox SET status='INIT', attempts=0, retry_at=0, last_error=NULL
WHERE event_id='替换为实际事件ID' AND status='FAILED';
```

- `growth.outbox.immediate` 默认开启，关闭后由轮询任务投递。
- 每隔 `growth.outbox.monitor-ms`（默认 60000）按库记录待处理及失败消息数和最早创建时间。积压超过 5 分钟输出 WARN，有隔离消息输出 ERROR。可按 `Outbox manual recovery required` 配置日志告警。
- 每隔 `growth.outbox.archive-ms`（默认 60000）将已消费超过 `growth.outbox.retention-days`（默认 30）天的消息移入同库 `outbox_archive`，每库每轮最多 10 批，每批 500 条。复制和删除在同一事务中完成。归档表保留原消息用于迟到重放校验，不自动清空。

## 排查与对账

在用户分库检查消息是否发送、消费者是否实际完成。确认后仍未消费的记录会进入补偿流程。长期失败应检查日志、消费者及原始数据，避免无休止重试占用队列。

```sql
SELECT o.event_id, o.kind, o.attempts, o.status, o.last_error, o.retry_at
FROM outbox o LEFT JOIN ledger l ON l.event_id = o.event_id
LEFT JOIN award_record r ON r.event_id = o.event_id
WHERE l.event_id IS NULL AND (r.event_id IS NULL OR r.status = 'PENDING') ORDER BY o.retry_at LIMIT 100;
```

在公共库核对所有有限库存。等待同步队列清空后，镜像扣减与同步凭据数应一致。进一步按活动奖品 ID 汇总八张抽奖订单表的 result_id，对齐最终中奖数。

```sql
SELECT a.id, a.initial_stock, a.remaining, COUNT(r.order_id) AS receipts
FROM activity_award a LEFT JOIN stock_receipt r ON a.id=r.prize_id
WHERE a.initial_stock >= 0
GROUP BY a.id,a.initial_stock,a.remaining
HAVING a.initial_stock - a.remaining <> COUNT(r.order_id);
```

Redis 查看 `ZCARD {growth}:due` 和 `GET {growth}:left:103`。MySQL 余量可能短暂落后，出现负数、重复发奖或长时间差异时先降级停流再核对。
