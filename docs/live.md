# 真实中间件运行手册

需要 Java 17、MySQL 8、Redis 5 及以上、RabbitMQ 和 ZooKeeper。使用独立测试实例和独立队列命名空间，避免连接共享业务数据。应用在启动时建表，账号需要在指定库拥有建表、索引、外键及读写权限。

## 行为激励与积分账户升级

空库自动建表。已有 MySQL 库先备份并停止写入。只支持积分奖的早期版本先执行[奖品升级](rewards.md)中的两份 DDL。

1. 记录原活动的签到奖励，确认平台统一奖励值。配置库执行一次 [upgrade-behavior-catalog.sql](../scripts/upgrade-behavior-catalog.sql)，两个用户库分别执行一次 [upgrade-behavior-user.sql](../scripts/upgrade-behavior-user.sql)。
2. 启动新版自动建表。演示模式仅在行为配置表为空时加载 [behavior-demo.sql](../src/main/resources/behavior-demo.sql)。非演示环境按需配置，例如 `INSERT INTO behavior_reward VALUES ('CHECK_IN',20,'DAY',1,true);`。
3. 旧版按活动签到的流水保留。旧事件没有可靠的签到业务日期，升级不会反推签到记录。建议在上海时间跨日时切换，避免同一天按新旧两种规则领奖。客户端同步切换到平台签到和钱包接口。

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

另建 growth_0、growth_1 和 growth_2 三个空库。保持上面的连接环境变量。首次演示使用 [demo.sql](../src/main/resources/demo.sql)，应用只在活动表为空且 GROWTH_DEMO 为 true 时写入示例。生产数据与测试数据请使用不同实例。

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
java -jar target/growth-platform-2.0.0.jar --spring.profiles.active=live
```

另开终端执行 `./scripts/smoke.ps1`。运行中在 zkCli 使用 `set /growth/draw-qps 0` 暂停，使用 `set /growth/draw-qps 100` 恢复。Guava RateLimiter 允许短时突发，多个实例不共享配额。首次加载前、删除节点后默认关闭。非法数值忽略，短时失联沿用最后一次有效值。

## 排查与对账

在用户分库检查消息是否发送、消费者是否实际完成。确认后仍未消费的记录会进入补偿流程。长期失败应检查日志、消费者及原始数据，避免无休止重试占用队列。

```sql
SELECT o.event_id, o.kind, o.attempts, o.sent, o.retry_at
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
