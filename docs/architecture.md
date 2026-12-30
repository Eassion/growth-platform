# 架构与故障推演

## 三个业务模块

| 模块 | 负责写入 | 对外能力 |
| --- | --- | --- |
| 用户行为激励 | behavior_reward、behavior_record | 签到、可信业务行为奖励、幂等与限次 |
| 积分账户 | wallet、ledger 的积分变动 | 查询余额、积分入账、兑换扣款 |
| 抽奖活动 | 活动配置、account、订单、发奖记录及次数流水 | 兑换、抽奖、解锁、发奖 |

三个模块在同一个应用内运行，共享用户分片路由，发奖通过 outbox 投递。行为奖励不需要活动 ID。用户在多个活动兑换时共享同一笔积分余额，每个活动独立累计抽奖进度。

演示配置见 [behavior-demo.sql](../growth-app/src/main/resources/db/demo/behavior-demo.sql)。签到每天一次，分享每天最多三次，邀请每天最多五次，注册终身一次。分享、邀请和注册由可信业务验证后调用 `BehaviorRewards.reward`，重试必须沿用原业务 ID。客户端不能自行指定行为与积分金额。

## 为什么移除独立策略表

旧版 strategy.rule_models 保存规则列表，strategy_award.rule_models 却引用规则树。新版把三种变化分开。pool_rule 决定进入哪个池，pool_award 决定权重，activity_award 管理共享库存与规则入口。积分奖池与默认奖池共用结算路径，防止高积分用户跳过库存扣减。

```mermaid
flowchart LR
  A[活动] --> B[资格校验与奖池选择]
  B --> C[奖池]
  C --> D[池内奖品权重]
  D --> E[活动奖品及库存]
  E --> F[奖品定义]
  E --> G[解锁与库存规则树]
  G --> H[无限积分兜底]
```

领域层定义抽奖模板、组合节点和库存端口。应用层编排账户与活动查询端口。基础设施层实现 SQL、Redis、消息与配置监听。HTTP 入口只处理请求及错误映射。

## 一次抽奖的提交边界

```mermaid
sequenceDiagram
    participant U as 调用方
    participant A as 抽奖应用
    participant DB as 用户分库
    participant R as Redis
    participant MQ as RabbitMQ
    U->>A: 用户、活动、请求键
    A->>DB: 事务 A 锁账户、查旧单、扣次数、写候选奖与快照
    A->>R: 规则树内按订单预占并加入延迟集合
    A->>DB: 事务 B 条件结算、累计完成数、保存奖品快照和发奖事件
    A-->>U: 已结算的抽奖结果
    DB->>MQ: 提交后立即投递，定时任务补发
    MQ->>DB: 消费事务执行发奖策略并回写状态
```

- 首次受理行为时创建平台钱包。成功兑换时才创建对应活动账户。抽奖先锁钱包，再查用户、活动、请求键的唯一组合。重放使用原订单。新请求单独锁定活动账户，扣次 SQL 还要求 tickets > 0。结算 SQL 限定 result_id 为空，只有首次更新成功的事务写发奖事件。用户维度串行保护跨活动积分，代价是同一热点用户存在锁等待。
- **次数与积分**。签到使用上海自然日作为业务 ID，其他行为由可信业务提供唯一标识。按用户、行为和业务 ID 派生事件 ID。锁钱包后先查重，再按天或累计限次。行为记录、积分流水与余额同事务提交。兑换以 SPEND 扣款流水查重，扣积分、加次数和两条流水同事务提交。总、日、月计数在同一账户行维护，跨期惰性重置。历史明细从订单回溯。资格、积分阈值和抽样快照只在首次受理时判断。
- **中途宕机**。超过 5 秒未结算的订单由扫描任务重新驱动，沿用候选奖与此前完成次数。规则树必须保持不变。已上线活动按不可变配置管理，调整方案使用新的活动及活动奖品 ID。当前进程按首次访问缓存，无在线配置版本迁移。
- **库存**。Redis Lua 原子执行订单去重、非负检查、SETNX、DECR 和 ZADD。延迟 1.5 秒后，调度器按批读取到期任务，按活动奖品 ID 分组。每组在独立事务内用一条多行 `INSERT IGNORE` 写入 stock_receipt，按实际新增凭据数一次性扣减库存。订单主键过滤重放，全组重复时跳过扣减。库存不足则整组回滚，其他奖品照常处理。每批用一条 ZREM 删除所有已提交分组的任务，确认失败可安全重放。
- **连续消费**。默认满 512 条且全部确认后立即拉下一批。每轮最多 8 批，批间检查 1 秒时间预算。空队列、尾批、部分失败或确认异常均提前结束本轮。参数和压测见[库存同步批次对比](stock-benchmark.md)。
- **立即投递**。事务提交后，有界线程池直接复用事件载荷。单条条件更新按事件 ID 领取 `INIT` 且 `attempts=0` 的消息。只有更新一行才发送，重复通知不会绕过退避时间。
- **定时补偿**。线程池已满或进程中断时由轮询任务接管。任务在 READ COMMITTED 短事务中用 `FOR UPDATE SKIP LOCKED` 批量领取到期消息，每库每轮最多 4 批，每批 100 条。
- 两种方式均写入 10 秒租约，在事务外发送持久消息，等待 RabbitMQ 确认的上限为 4 秒。确认结果只回写租约、尝试次数匹配且仍处于 SENDING 的记录。
- 消费者先锁定对应的 outbox 行，再按[奖品快照](rewards.md)执行策略。积分和次数另记 ledger。业务变更和 CONSUMED 同事务提交。确认后 60 秒仍处于 SENT 的事件由轮询任务补发。重试耗尽后隔离，详见[消息表升级与运维](live.md#消息表升级与运维)。
- **故障隔离**。独立调度线程避免 broker 确认等待阻塞库存任务。Redis 不可用或计数键缺失时停止发放有限奖，待恢复后继续处理。不能按滞后的数据库余量自动补 Redis。Redis 全量丢失需停流并核对订单、同步流水及持久化备份。单机 Redis 和异步复制无法保证灾难切换零丢失。预占标记须保留至活动完结、待恢复订单清空后再归档。

## 规则与算法

[Catalog](../growth-activity/src/main/java/io/growth/activity/infrastructure/persistence/Catalog.java) 先装配过滤器，再按优先级装配奖池选择器。工厂将 BLACKLIST、MIN_POINTS、POINTS_POOL、DEFAULT 解释为责任链节点。最后一条选择规则必须是 DEFAULT。

### 抽奖后的规则树

加载活动时，`Catalog` 读取 `rule_node` 和奖品配置，校验无限库存奖只能是积分奖。每个活动单独创建一次 [RuleTreeBuilder](../growth-activity/src/main/java/io/growth/activity/domain/rule/RuleTreeBuilder.java) 构建会话。所有奖品按 `node_id` 复用已构建的节点，跨活动隔离。构建时拒绝环、缺失节点、未知类型和非法兜底奖。复用子树时将其高度计入路径，整条路径最多 32 个节点。

以活动 3 为例，奖品 302、303 的根节点和 304 解锁成功后的分支共用同一个 `STOCK` 节点。抽奖时从 `RuleContext` 读取候选奖品、订单号和次数，节点本身不保存用户状态。

| 类型 | 执行逻辑 |
| --- | --- |
| UNLOCK | 此前已完成次数达到门槛时走 pass，否则走 fail |
| DAILY_UNLOCK | 本次抽奖的当日序号达到门槛时走 pass，否则走 fail |
| STOCK | 原子预占成功时返回候选奖品，库存不足时走 fail |
| FALLBACK | 返回本活动配置的无限库存积分奖 |

新增节点时实现 [RuleNodeFactory](../growth-activity/src/main/java/io/growth/activity/domain/rule/RuleNodeFactory.java)，标注 `@Component`，用 `kinds()` 声明支持的类型，在 `create()` 中校验参数和分支并返回不可变节点。Spring 自动注入所有工厂，同一类型重复注册会导致启动失败。

### 抽奖算法

设奖品数为 n，正整数权重之和为 W，所有权重的最大公约数为 g。令 S = W / g。原始票号范围为 [0,W)，W 必须能用正 int 表示。

| 算法 | 构建 | 单次查询 | 内存 | 适用情况 |
| --- | --- | --- | --- | --- |
| TABLE | O(n+S) | O(1) | O(S) | S 不超过 100000，按压缩权重填充 long 数组 |
| BINARY | O(n) | O(log n) | O(n) | 大权重范围，查找第一个大于票号的累计权重 |

上表按固定宽度整数计算。TABLE 的 `draw()` 从 [0,S) 均匀抽取下标。`at(ticket)` 接受原始票号，通过整除 g 定位压缩槽位，与 BINARY 保持逐票一致。活动 3 的权重 55、25、15、5 压缩成 11、5、3、1，100 个槽位缩减为 20 个。若 g 为 1，槽位数不变。超过压缩上限仍需显式选择 BINARY。

## 分库分表

Java String.hashCode 得到 h，slot = (h ^ (h >>> 16)) & 7。库号为 1 + (slot >>> 2)，表号为 slot & 3。AOP 在事务打开之前写入线程上下文，AbstractRoutingDataSource 选择物理连接，MyBatis 插件仅把固定占位符替换为受控后缀，finally 恢复原上下文。跨路由事务被拒绝。调度线程按已知物理表枚举待办，恢复时重新按用户路由。

8 个槽是固定拓扑，不能直接修改掩码扩容。上线扩容需要引入槽位映射版本、迁移存量、核对双写和灰度切读。MyBatis 一级缓存仅在当前事务内使用，不启用跨库二级缓存。

## 面试可现场演示

| 追问 | 证据 |
| --- | --- |
| 同一请求重试 48 次会怎样 | ActivityTest.concurrentReplayAndRecovery 比对订单、次数和余额 |
| 不同请求争抢同一账户会怎样 | concurrentDistinctDrawsCannotOverdraw 用 32 个不同请求争抢 3 张票 |
| 同批消息部分未确认怎么办 | onlyConfirmedEventsLeaveTheRetryQueue 验证拒绝、超时和成功分别处理 |
| 处理到一半断电怎么办 | 同一用例人工停在预占后，再运行 resume |
| 消息确认后没有入账怎么办 | MessagingTest.outboxRetriesAndReconciles 注入发送失败和丢失回执 |
| 哪个表拥有手机等稀缺奖品的库存 | activity_award 拥有库存，pool_award 只持权重。活动 3 包含限量实物奖 |
| 如何紧急关闭抽奖 | ZooKeeper 节点写 0，HTTP 返回 503，已受理订单继续恢复 |
| 如何证明没有超发 | 核对有限奖订单数、Redis 余量、stock_receipt 数量和 MySQL 余量 |
