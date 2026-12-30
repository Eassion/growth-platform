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
java -jar target/growth-platform-2.0.0.jar
```

启动后打开 [幸运大转盘](http://127.0.0.1:8080/)。默认用户为 `alice`，点击右上角头像可切换演示用户。先签到领取 20 积分，再选择奖池，用 10 积分兑换 3 次抽奖机会。点击转盘中央抽奖，打开「我的奖品」查看最近 50 条中奖记录和发放状态。

[前端源码](src/main/resources/static) 随 Spring Boot 打包，无需 Node.js 或单独启动前端服务。页面按内置演示活动配置奖品、文案和兑换价格，默认展示活动 3。若修改活动配置，请同步更新页面。抽奖结果、余额和奖品记录以服务端为准。

另开 PowerShell 执行 `./scripts/smoke.ps1`。脚本生成独立用户，签到后等积分到账，重复兑换、重复抽奖，检查事件、订单和最终余额。项目自带的 Maven 设置指向 HTTPS Maven Central，可按本地镜像情况省略。

## 业务模块

- [用户行为激励](src/main/java/io/growth/behavior/BehaviorRewards.java) 按平台规则校验行为、限制次数并生成奖励事件。签到面向用户开放，其他行为仅供可信业务调用。
- [积分账户](src/main/java/io/growth/wallet/PointsWallet.java) 管理用户唯一的钱包、积分收支和流水。
- [抽奖活动](src/main/java/io/growth/activity) 管理兑换、次数、奖池和发奖。各活动独立计次，共享平台积分。

旧版 MySQL 升级及规则初始化见[联调手册](docs/live.md)。原活动路径下的签到接口已移除，积分余额请从平台钱包查询。

## HTTP 接口

服务默认仅监听 127.0.0.1。以下使用用户 alice 和活动 1 举例。用户 ID 和幂等键允许 1 到 64 位小写字母、数字、短横线或下划线。调用方在网络超时时应复用相同键。

| 方法 | 路径 | 业务结果 |
| --- | --- | --- |
| GET | /users/alice/checkin | 返回上海当日签到状态 checkedIn |
| GET | /users/alice/awards | 返回用户跨活动最近 50 条奖品记录，含活动 ID、创建时间与奖品详情 |
| POST | /users/alice/checkin | 全平台每个上海自然日签到一次，演示奖励 20 积分，返回事件 ID |
| GET | /users/alice/wallet | 查询平台积分余额 points |
| POST | /activities/1/users/alice/exchange | 传 Idempotency-Key，扣 10 积分，异步发 3 次抽奖机会 |
| POST | /activities/1/users/alice/draw | 传 Idempotency-Key，返回订单、奖池、活动奖品 ID 和标题 |
| GET | /activities/1/users/alice/awards/{orderId} | 查询本活动下本人订单的奖品类型、实际发放值和状态 |
| GET | /activities/1/users/alice | 返回 tickets、used、completed |

签到、兑换、发奖通过事件入账。收到事件 ID 后查询余额确认到账。抽奖接口返回的中奖结果先于积分发放。余额不足、次数耗尽和活动关闭返回 409，黑名单返回 403，限流返回 429，降级返回 503。

## 演示活动

[demo.sql](src/main/resources/demo.sql) 的活动 1 每日可抽 30 次、每月 300 次、累计 1000 次。账户余额满 100 积分进入二分奖池，其他用户进入查表奖池。5 积分奖和 100 积分奖共享各自的活动库存。100 积分奖要求此前完成两次抽奖，未解锁或库存不足时发 1 积分。中奖判断使用扣次事务中的快照。

[多奖品演示](src/main/resources/rewards-demo.sql) 提供两个额外活动。

- 活动 2 每天前两次发 1 积分，第 3 次起获得 10 元优惠券，库存用完回退到 1 积分。启动应用后执行 `./scripts/smoke.ps1 -Coupon` 即可验证。
- 活动 3 包含随机积分、额外抽奖次数、7 天会员和纪念杯。纪念杯从当日第 3 次起才有资格获得，仍需命中权重并有库存。

两种门槛分别使用累计已完成次数和当日扣次序号。详见[发奖流程与旧库升级](docs/rewards.md)。

## 阅读顺序

1. [抽奖模板](src/main/java/io/growth/domain/DrawTemplate.java) 固定受理、决策、结算顺序。
2. [活动模型](src/main/java/io/growth/domain/Campaign.java) 与 [概率算法](src/main/java/io/growth/domain/Lottery.java) 只依赖 JDK。
3. [账户事务](src/main/java/io/growth/infra/JdbcAccounts.java) 和 [分片组件](src/main/java/io/growth/infra/Shards.java) 管理写入边界。
4. [恢复任务](src/main/java/io/growth/infra/Recovery.java)、[消息投递](src/main/java/io/growth/infra/Delivery.java) 与 [库存同步](src/main/java/io/growth/infra/StockSync.java) 处理异步一致性。
5. [本地测试](src/test/java/io/growth/PlatformTest.java) 和 [中间件测试](src/test/java/io/growth/MiddlewareTest.java) 提供可执行的故障样例。

## 使用边界

这是可运行的面试项目。用户身份由 URL 模拟，积分、次数、会员和券在平台内发放，实物生成待发货记录。对公网开放前需要接入认证、活动管理权限和审计。当前未接入真实流量，无法据此声称 MAU 增长或生产级吞吐。
