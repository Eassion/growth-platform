# 用增玩法服务平台

Java 17 · Spring Boot 3.4 · MyBatis · MySQL 8 · Redis · RabbitMQ · ZooKeeper

围绕签到返积分、积分兑换次数、分层抽奖和异步发奖实现的模块化单体。活动直接管理奖池，奖池拥有独立权重，多个奖池共享活动奖品库存。项目参考 [big-market-dxw](https://github.com/dxw2544523082/big-market-dxw)，新版数据库独立初始化，未迁移旧数据。

[数据库表结构](数据库表结构.md) · [架构与故障推演](docs/architecture.md) · [真实中间件联调](docs/live.md) · [测试记录](docs/verification.md) · [HTTP 压测与复盘](docs/benchmark.md)

## 性能与一致性

以下数据来自多奖品改造前的积分版。在本机 32 并发、每版 3 轮共 6,000 次 HTTP 抽奖的对比中，吞吐量从 262.2 增至 352.6 次/秒，HTTP 结束后等待全量积分到账的中位时间从 43.25 秒降至 8.68 秒。每轮 500 份限量奖、1,500 份兜底奖均已核对订单与入账流水。详见[压测口径与原始记录](docs/benchmark.md)。

## 本地运行

安装 JDK 17 或 21 和 Maven 3.9。默认使用三个 H2 内存库、本地库存和进程内投递，仍走真实事务、分片插件、规则树和补偿任务。重启清空数据。

```shell
mvn -s maven-settings.xml package
java -jar growth-app/target/growth-app-2.0.0.jar
```

启动后打开 [幸运大转盘](http://127.0.0.1:8080/)。默认用户为 `alice`，点击右上角头像可切换演示用户。先签到领取 20 积分，再选择奖池，用 10 积分兑换 3 次抽奖机会。点击转盘中央抽奖，打开「我的奖品」查看最近 50 条中奖记录和发放状态。

[前端源码](growth-app/src/main/resources/static) 随 Spring Boot 打包，无需 Node.js 或单独启动前端服务。页面按内置演示活动配置奖品、文案和兑换价格，默认展示活动 3。若修改活动配置，请同步更新页面。抽奖结果、余额和奖品记录以服务端为准。

另开 PowerShell 执行 `./scripts/smoke.ps1`。脚本生成独立用户，签到后检查积分余额，重复兑换、重复抽奖，检查事件、订单和最终余额。项目自带的 Maven 设置指向 HTTPS Maven Central，可按本地镜像情况省略。

## 代码组织

入口为 [GrowthApplication](growth-app/src/main/java/io/growth/GrowthApplication.java)。根目录的 Maven 父工程统一管理版本并聚合构建。只有 `growth-app` 打包为可执行的 Spring Boot JAR。

| Maven 子模块 | 职责 |
| --- | --- |
| `growth-app` | 启动入口、环境配置、建表与演示资源、集成测试 |
| `growth-activity` | 活动、抽奖、库存与恢复任务 |
| `growth-award` | 奖品快照和发奖 |
| `growth-behavior` | 签到及行为激励 |
| `growth-wallet` | 积分账户和流水 |
| `growth-messaging` | 事件持久化、投递与消费 |
| `growth-infrastructure` | 分片路由、建表组件和限流 |
| `growth-shared` | 事件契约、异常与通用 HTTP 处理 |

在根目录执行 `mvn -s maven-settings.xml clean verify` 验证所有模块。业务模块内部按职责组织 Java 包。

| 包 | 职责 |
| --- | --- |
| `interfaces` | 处理 HTTP 请求、参数和响应 |
| `application` | 协调业务用例、事务与事件 |
| `domain` | 定义业务规则、模型及仓储接口 |
| 业务包内的 `infrastructure` | 实现 JDBC 仓储、库存访问和恢复任务 |
| 根包下的 `infrastructure` | 提供分片路由、消息投递和限流 |
| `shared` | 定义事件、业务异常与通用 HTTP 处理 |

启动时从 [db/schema](growth-app/src/main/resources/db/schema) 建表，演示数据放在 [db/demo](growth-app/src/main/resources/db/demo)。仅支持空库或结构已匹配的数据库，不提供旧库升级脚本。

## 业务模块

- [用户行为激励](growth-behavior/src/main/java/io/growth/behavior/application/BehaviorRewards.java) 按平台规则校验行为、限制次数并生成奖励事件。签到面向用户开放，其他行为仅供可信业务调用。
- [积分账户](growth-wallet/src/main/java/io/growth/wallet/application/PointsWallet.java) 管理用户唯一的钱包、积分收支和流水。
- [抽奖活动](growth-activity/src/main/java/io/growth/activity) 管理兑换、次数、奖池和抽奖结算。各活动独立计次，共享平台积分。
- [奖品发放](growth-award/src/main/java/io/growth/award/application/AwardDispatcher.java) 按中奖快照分发奖励，记录处理状态。

MySQL 建库及规则初始化见[联调手册](docs/live.md)。原活动路径下的签到接口已移除，积分余额请从平台钱包查询。

## HTTP 接口

服务默认仅监听 127.0.0.1。以下使用用户 alice 和活动 1 举例。用户 ID 和幂等键允许 1 到 64 位小写字母、数字、短横线或下划线。调用方在网络超时时应复用相同键。

| 方法 | 路径 | 业务结果 |
| --- | --- | --- |
| GET | /users/alice/checkin | 返回上海当日签到状态 checkedIn |
| GET | /users/alice/awards | 返回用户跨活动最近 50 条奖品记录，含活动 ID、创建时间与奖品详情 |
| POST | /users/alice/checkin | 全平台每个上海自然日签到一次，演示奖励 20 积分，返回事件 ID |
| GET | /users/alice/wallet | 查询平台积分余额 points |
| POST | /activities/1/users/alice/exchange | 传 Idempotency-Key，同一事务扣 10 积分并增加 3 次抽奖机会 |
| POST | /activities/1/users/alice/draw | 传 Idempotency-Key，返回订单、奖池、活动奖品 ID 和标题 |
| GET | /activities/1/users/alice/awards/{orderId} | 查询本活动下本人订单的奖品类型、实际发放值和状态 |
| GET | /activities/1/users/alice | 返回 tickets、used、completed |

签到与兑换成功返回时已到账，返回的事件 ID 对应流水。抽奖结算后异步发奖，到账状态以发奖记录为准。已有 MySQL 用户库请先按[消息表升级和运维说明](docs/live.md#消息表升级与运维)迁移。余额不足、次数耗尽和活动关闭返回 409，黑名单返回 403，限流返回 429，降级返回 503。

## 演示活动

[demo.sql](growth-app/src/main/resources/db/demo/demo.sql) 的活动 1 每日可抽 30 次、每月 300 次、累计 1000 次。账户余额满 100 积分进入二分奖池，其他用户进入查表奖池。5 积分奖和 100 积分奖共享各自的活动库存。100 积分奖要求此前完成两次抽奖，未解锁或库存不足时发 1 积分。中奖判断使用扣次事务中的快照。

[多奖品演示](growth-app/src/main/resources/db/demo/rewards-demo.sql) 提供两个额外活动。

- 活动 2 每天前两次发 1 积分，第 3 次起获得 10 元优惠券，库存用完回退到 1 积分。启动应用后执行 `./scripts/smoke.ps1 -Coupon` 即可验证。
- 活动 3 包含随机积分、额外抽奖次数、7 天会员和纪念杯。纪念杯从当日第 3 次起才有资格获得，仍需命中权重并有库存。

两种门槛分别使用累计已完成次数和当日扣次序号。详见[发奖流程](docs/rewards.md)。

## 阅读顺序

1. [抽奖模板](growth-activity/src/main/java/io/growth/activity/domain/DrawTemplate.java) 固定受理、决策、结算顺序。
2. [活动模型](growth-activity/src/main/java/io/growth/activity/domain/Campaign.java) 与 [概率算法](growth-activity/src/main/java/io/growth/activity/domain/Lottery.java) 只依赖 JDK。
3. [账户事务](growth-activity/src/main/java/io/growth/activity/infrastructure/persistence/JdbcAccounts.java) 和 [分片组件](growth-infrastructure/src/main/java/io/growth/infrastructure/datasource/Shards.java) 管理写入边界。
4. [恢复任务](growth-activity/src/main/java/io/growth/activity/infrastructure/jobs/Recovery.java)、[消息投递](growth-messaging/src/main/java/io/growth/infrastructure/messaging/Delivery.java) 与 [库存同步](growth-activity/src/main/java/io/growth/activity/infrastructure/stock/StockSync.java) 处理异步一致性。
5. [本地测试](growth-app/src/test/java/io/growth/integration) 和 [中间件测试](growth-app/src/test/java/io/growth/integration/MiddlewareTest.java) 提供可执行的故障样例。

## 使用边界

这是可运行的面试项目。用户身份由 URL 模拟，积分、次数、会员和券在平台内发放，实物生成待发货记录。对公网开放前需要接入认证、活动管理权限和审计。当前未接入真实流量，无法据此声称 MAU 增长或生产级吞吐。
