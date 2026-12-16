# 奖品与次数解锁

## 本地体验

按 [README](../README.md) 启动服务，在另一个 PowerShell 窗口运行 `./scripts/smoke.ps1 -Coupon`。脚本使用新用户签到、兑换并抽奖。活动 2 会把每次候选奖设为优惠券，方便观察门槛。第 1、2 抽各发 1 积分，第 3 抽发一张券。重复提交第 1 抽不会推进进度。

| 规则节点 | 取值时机 | 示例 |
| --- | --- | --- |
| UNLOCK | 受理时冻结此前累计已完成数 completed_before | 活动 1 配置 2，此前已完成两次才有资格抽中 100 积分 |
| DAILY_UNLOCK | 扣次时冻结当天序号 day_draw_no，包含本次 | 活动 2 和 3 配置 3，上海时间每天第 3 抽起放行 |
| STOCK | 仅在解锁后预占有限库存 | 库存不足时转入兜底分支 |
| FALLBACK | 直接返回本活动的无限库存积分奖 | 活动 2 发 1 积分，活动 3 发随机积分 |

跨日重试使用订单上原有的序号。账户日计数在次日首次扣次时重置。门槛由 rule_node.argument_value 配置，解锁只决定领取资格，奖池仍按权重抽样。修改已发布配置可能改变待恢复订单的决策，应使用独立活动 ID。

## 发奖策略

[示例 SQL](../src/main/resources/rewards-demo.sql) 中的 award_config 为 JSON 文本，参数均为正整数。积分和次数不超过 INT 上限，会员单次不超过 36500 天。

| 类型 | 配置 | 消费成功后的处理 |
| --- | --- | --- |
| CREDIT | `{"amount":5}` 或 `{"min":1,"max":10}` | 增加钱包积分，随机值在结算时从闭区间抽取一次 |
| TICKET | `{"count":2}` | 追加本活动的票数，原日、月和累计限制继续生效 |
| COUPON | `{"couponId":1001}` | 以订单号为唯一券实例号，1001 为模板 ID |
| MEMBER | `{"days":7}` | 从当前时间和已有到期时间中的较晚者起续期，每天按 24 小时计算 |
| PHYSICAL | `{"skuId":2001}` | 生成待发货记录，不调用外部物流 |

结算事务同时保存订单结果、award_record 和 outbox。消息沿用 AWARD 及唯一 event_id，跨类型参数从同分库的发奖记录读取。消费者锁定事件，校验消息并调用 [AwardDispatcher](../src/main/java/io/growth/infra/AwardDispatcher.java)。只有 PENDING 记录可以推进。积分和次数写入 ledger，会员更新 membership，券实例与实物履约信息直接由 award_record 承载。所有修改同事务提交。对账任务同时检查资产流水和已处理奖品记录，避免没有余额变化的奖品被反复补发。

调用 `GET /activities/2/users/{user}/awards/{orderId}` 查询。成功发券后 type 为 COUPON，value 为 1001，status 为 ISSUED。未消费时为 PENDING。实物为 AWAITING_SHIPMENT，表示等待履约。示例未实现电商核销、地址采集或物流发货。接口按路径用户和活动过滤，身份认证仍由接入方负责。

## 从积分版升级

空库自动建表。本地 H2 重启即加载新结构。以下步骤仅适用于已有积分版 MySQL 8 库，DDL 会改变表结构，先备份，按版本执行一次。

1. 停止接收新业务，旧服务保持运行至八张订单表均无 result_id 为空的行，所有旧 outbox 事件均已在 ledger 入账，库存延迟队列已清空。停止旧服务。
2. 在 growth_0 执行 [upgrade-awards.sql](../scripts/upgrade-awards.sql)，保留原积分金额。在 growth_1、growth_2 各执行一次 [upgrade-orders.sql](../scripts/upgrade-orders.sql)。
3. 先完成[行为模块升级](live.md)中的配置库和用户库变更，再启动新服务自动创建 award_record 与 membership。历史订单保持原结果，旧订单缺失的当日序号记 0，不补造历史发奖快照。
4. 已有库不会自动导入演示数据。若为隔离演示库且 ID 未被占用，可另行导入 rewards-demo.sql。首次开放新活动前按[联调手册](live.md)初始化对应的 Redis 库存。不要重置已售出的库存。
