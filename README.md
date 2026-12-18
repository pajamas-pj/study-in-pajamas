# Study_in_Pajamas 被窝学堂 · 在线教育服务平台

> 基于 **Spring Cloud Alibaba 微服务架构** 的在线教育平台，模拟真实互联网教育业务场景，覆盖**网关鉴权、课程学习、互动问答、商品交易、优惠营销、库存与支付**等核心链路。

## 目录

- [项目简介](#项目简介)
- [技术栈](#技术栈)
- [系统架构](#系统架构)
- [模块说明](#模块说明)
- [核心功能与技术亮点](#核心功能与技术亮点)
- [核心设计要点](#核心设计要点)
- [RabbitMQ 消息契约](#rabbitmq-消息契约)
- [基础设施依赖](#基础设施依赖)
- [快速开始](#快速开始)
- [CI/CD 与部署](#cicd-与部署)
- [测试](#测试)
- [目录结构](#目录结构)
- [License](#license)

---

## 项目简介

被窝学堂是一套完整的微服务在线教育解决方案，实现了从「注册登录 → 选购课程 → 下单支付 → 开课学习 → 进度追踪 → 互动问答 → 签到积分 → 赛季排行」的完整业务闭环，并针对学习进度高并发上报、海量榜单数据持久化、秒杀领券、分布式事务、订单幂等等高并发、高一致性场景做了专门设计。

**技术关键词**：微服务拆分、网关统一鉴权、JWT 双令牌无感刷新、OpenFeign 声明式调用、Seata TCC/AT 分布式事务、COLA 状态机、Redisson 注解式分布式锁、RabbitMQ 异步解耦、Redis 多数据结构应用、MyBatis-Plus 动态表名分表、XXL-JOB 分布式调度、微信支付 APIv3。

---

## 技术栈

| 分类 | 技术 |
|------|------|
| 语言 / 基础框架 | Java 11 · Spring Boot 2.7.2 · Spring Cloud 2021.0.3 · Spring Cloud Alibaba 2021.0.4.0 |
| 注册 / 配置中心 | Nacos（服务发现 + 配置中心 + 动态路由） |
| 网关 | Spring Cloud Gateway（WebFlux 响应式）· 自定义 GlobalFilter 鉴权 |
| 服务调用 | OpenFeign + LoadBalancer（`pj-api` 统一管理 FeignClient，OkHttp 连接池） |
| 服务保护 | Sentinel（依赖引入，规则经 Nacos / Sentinel 控制台下发） |
| 数据访问 | MyBatis-Plus 3.4.3 · MySQL 8.0（分页上限 1000 · 动态表名分表） |
| 缓存 | Redis（String / Hash / Set / ZSet / BitMap）· Redisson 3.13.6（注解式分布式锁）· Caffeine（本地缓存） |
| 消息队列 | RabbitMQ（Topic / Direct / 延迟消息，统一 `RabbitMqHelper`） |
| 分布式事务 | Seata（AT 全局事务 + TCC 分支事务，空回滚 / 幂等 / 防悬挂） |
| 状态机 | COLA StateMachine 4.3.2 |
| 定时任务 | XXL-JOB 2.3.1（分片广播 · 任务调度中心） |
| 支付 | 微信支付 APIv3（`wechatpay-apache-httpclient` 0.4.8） |
| 搜索 | Elasticsearch（通过 `SearchClient` 对接外部 `search-service`） |
| 工具 / 文档 | Hutool 5.8.11 · Lombok · knife4j 4.1.0（OpenAPI 接口文档） |

---

## 系统架构

```
┌──────────────────────────────────────────────────────────────┐
│                     客户端（小程序 / H5 / 管理端）                │
└───────────────────────────────┬──────────────────────────────┘
                                │ HTTP
┌───────────────────────────────▼──────────────────────────────┐
│                   pj-gateway :10010                           │
│      Spring Cloud Gateway · JWT 验签 · 白名单 · 动态路由          │
└───────────────────────────────┬──────────────────────────────┘
                                │ 透传 user-info / requestId
   ┌────────┬────────┬──────────┼─────────┬───────────┬─────────┐
   ▼        ▼        ▼          ▼         ▼           ▼
 pj-user   pj-auth  pj-course  pj-exam  pj-trade   pj-promotion
  8081     10011     8082      8083      8084        8086
                                        │  Seata TCC / OpenFeign
                                        ├──▶ pj-stock 8085       库存 TCC 冻结
                                        ├──▶ pj-promotion 8086   优惠券 TCC 冻结
                                        └──▶ pj-pay 8088         微信支付下单 / 回调

   直连服务（不经网关）：
   pj-learning :8089   学习课表 / 进度上报 / 签到 / 积分排行 / 互动问答
   pj-remark   :8087   通用点赞（Redis Set / ZSet + MQ 异步计数）

   异步层（RabbitMQ）：order.pay → 建课表 · like.record → 点赞数回写
   调度层（XXL-JOB）：积分榜单分片持久化 · 支付 / 退款订单巡检
```

**请求上下文全链路透传**：网关解析 JWT 后将 `userId` 写入 `user-info` 请求头 → 各服务 `UseInfoInterceptor` 拦截并存入 `UserContext`（ThreadLocal）→ OpenFeign `RequestInterceptor` 将 `user-info` / `requestId` 继续透传到下游服务，配合 `RequestIdFilter` 将 `requestId` 注入 SLF4J MDC，实现全链路日志追踪。

---

## 模块说明

| 模块 | 类型 | 端口 | 服务名 | 数据库 | 职责 |
|------|------|------|--------|--------|------|
| `pj-gateway` | 网关 | 10010 | `gateway-service` | — | 统一入口、JWT 验签、路由转发、白名单、动态路由 |
| `pj-auth` | 认证 | 10011 | `auth-service` | —（Redis） | 登录 / 登出 / 令牌刷新，JWT 双令牌签发与轮换 |
| `pj-user` | 用户 | 8081 | `user-service` | `pj_user` | 用户注册、登录校验、当前用户信息、微信 OpenID 绑定 |
| `pj-course` | 课程 | 8082 | `course-service` | `pj_course` | 三级分类树、课程上/下架、章节目录、小节媒体、练习题绑定 |
| `pj-exam` | 题库 | 8083 | `exam-service` | `pj_exam` | 题目 CRUD（单选/多选/判断/简答）、通用业务关联绑定 |
| `pj-trade` | 交易 | 8084 | `trade-service` | `pj_trade` | 购物车、优惠试算、下单（Seata TCC）、订单状态、支付申请 |
| `pj-stock` | 库存 | 8085 | `stock-service` | `pj_stock` | 库存 TCC 冻结 / 扣减 / 回滚（幂等、防悬挂、空回滚） |
| `pj-promotion` | 营销 | 8086 | `promotion-service` | `pj_promotion` | 优惠券全生命周期、领券 / 兑换码、最优优惠试算、券 TCC |
| `pj-remark` | 互动 | 8087 | `remark-service` | `pj_remark` | 通用点赞（Set 记录 + ZSet 计数 + MQ 异步回写） |
| `pj-pay` | 支付 | 8088 | `pay-service` | `pj_pay` | 微信支付 APIv3、支付/退款单、回调验签、超时关单 |
| `pj-learning` | 学习 | 8089 | `learning-service` | `pj_learn` | 学习课表、进度上报、互动问答、签到、积分排行 |
| `pj-common` | 公共库 | — | — | — | 统一响应 / 异常、JSON 序列化、MyBatis-Plus、Redisson 锁、MQ、XXL-JOB 自动装配、工具类 |
| `pj-api` | Feign 客户端 + DTO | — | — | — | 各服务 FeignClient、Fallback、分类本地缓存 |

> `pj-pay` 为聚合模块：`pj-pay-api`（Feign SDK 客户端）、`pj-pay-domain`（支付 DTO / 常量）、`pj-pay-service`（支付业务实现），以「支付 SDK」形式被 `pj-trade` 调用。

**网关静态路由**：`/us/users/**`→user、`/as/auth/**`→auth（TokenRelay）、`/cs/courses/**`→course、`/es/questions/**`→exam、`/ts/**`→trade、`/ps/**`→promotion；其余服务直连访问。同时支持基于 Nacos 配置 `gateway-routes.json` 的**动态路由热更新**。

---

## 核心功能与技术亮点

### 1. 架构与网关（pj-gateway · pj-auth · pj-common · pj-api）

- **Nacos 服务注册 / 配置中心 / 动态路由**：共享配置 `shared-jdbc/redis/logs/feign/mq/xxljob/seata.yaml` 统一下发；网关监听 Nacos `gateway-routes.json`，`DynamicRouteLoader` 实时增量更新路由表，实现路由配置热更新。
- **网关统一鉴权**：基于 WebFlux `GlobalFilter` 实现登录拦截，`AntPathMatcher` 白名单机制对注册、登录、刷新等公共接口自动放行；校验通过后将用户信息透传至下游。
- **JWT 双令牌（Access + Refresh）**：基于 RS256 非对称签名，网关持有 JKS 密钥库本地验签，无需远程调用认证服务；refreshToken 存入 Redis，实现令牌轮换与无感刷新，支持主动下线；Web 端经 **HttpOnly + Secure + SameSite=Strict Cookie** 承载，小程序端经请求头透传，兼顾安全与跨域。
- **统一 Feign 客户端管理**：`pj-api` 集中管理全部 FeignClient 与 DTO，`DefaultFeignConfig` 统一注入 `Logger.FULL`、`user-info` 与 `requestId` 拦截器、LoadBalancer 负载均衡；为下游服务提供 `FallbackFactory` 降级兜底。
- **请求上下文**：`UseInfoInterceptor` + `UserContext`（ThreadLocal）解析网关透传的用户信息，贯穿服务与 Feign 调用全链路。
- **公共能力沉淀（pj-common）**：`R` 统一响应封装与全局异常处理（区分「网关来源」与「Feign 来源」响应策略）、**Long/BigInteger 全局转 String** 序列化（防精度丢失）、MyBatis-Plus 分页拦截器（上限 1000）、**Redisson 注解式分布式锁**（`@Lock`，SPEL 锁名 + 可重入/公平/读写锁 + 多种获取策略）、**RabbitMqHelper**（普通 / 延迟 / 异步发送，MDC requestId 透传）、XXL-JOB 自动装配、knife4j 接口文档。

### 2. 学习中心（pj-learning）

- **异步建课表**：监听 `order.topic / order.pay` 支付成功消息，异步构建用户课表，支持一次支付多门课程。
- **进度实时保存（高并发）**：视频播放高频进度上报采用「**Redis 缓存 + DelayQueue 延迟队列**」双重缓冲——写请求先合并进 Redis Hash，`DelayQueue` 每 20 秒延迟持久化落库，削峰填谷。
- **互动问答**：用户端提问 / 回答 / 评论，支持匿名发布；管理端对违规内容隐藏 / 显示；集成 Elasticsearch（`SearchClient`）支持按课程名称、查看状态检索问题。
- **月度签到**：Redis **BitMap** 存储签到记录，结合位移运算高效计算连续签到天数。
- **积分体系**：积分类型枚举绑定业务场景与上限规则；业务动作与积分变更通过 RabbitMQ 异步解耦（提问、回答、签到等事件驱动）。
- **赛季积分排行（海量数据）**：
  - Redis **ZSet** 实现本赛季积分实时排行，支撑高并发读写；
  - 历史数据采用**分库分表**策略，集成 MyBatis-Plus **动态表名插件 + ThreadLocal** 传递表名；
  - XXL-JOB **分片广播**路由策略配合多实例分页拉取 Redis 数据，实现海量榜单数据并行持久化入库；赛季结束 `unlink` 异步清除缓存数据。

### 3. 营销中心（pj-promotion）

- **优惠券全生命周期**：后台创建 / 发行 / 停用，支持多种领取方式，Redis 缓存券信息。
- **高并发领券**：校验全部脱离数据库——基于 Redis 校验库存（Hash INCR）、限领数量与兑换码目标，校验通过后发送 MQ 消息**异步落库**，支持手动领取与兑换码兑换。
- **兑换码生成算法**：轻量级「**加权校验位 + 序列号**」结构（仿 JWT 签名机制）+ Base32 编码，防止暴力破解；Redis **BitMap** 核销状态标记 + String 原子自增生成唯一序列，仅占用 512MB 内存即可支撑 2³²（超 10 亿）量级去重；异步线程池批量生成，兑换码短小（<10 位）、防重、防刷、高效。
- **分布式锁演进与落地**：
  - 初版：乐观锁解决库存超卖，`synchronized` 解决限领校验，AspectJ 解决事务失效，并调整事务 / 锁顺序解决单机锁失效；
  - 进阶：Redis `SETNX` 实现简单分布式锁；
  - 最终：**Redisson + AOP 注解**（`@Lock`）结合工厂模式 / 策略模式 / SPEL 表达式实现优雅分布式锁，解决锁误删与重入等问题。
- **最优优惠试算**：策略模式隔离折扣业务规则（满减 / 折扣 / 无门槛等），**回溯算法**解决优惠券排列组合难题，`CompletableFuture` 异步并行计算 + `CountDownLatch` 聚合 + `SynchronizedList` 保证线程安全，支持范围限定与优惠叠加，实现高并发下的快速试算与最优优惠方案推荐。
- **优惠券 TCC 冻结**：`@LocalTCC` 三段式 Try-Confirm-Cancel，配合 COLA 状态机管理用户券 LOCKED / USED / UNUSED 流转。

### 4. 交易中心（pj-trade）

- **购物车**：购物车 / 购物车项管理，加购、改量、删除；下单后通过 MQ 异步清理购物车。
- **下单（分布式事务）**：`@GlobalTransactional` 编排，经 OpenFeign 依次执行 **库存 TCC 冻结**（`stock-service`）与**优惠券 TCC 冻结**（`promotion-service`），任一失败即整体回滚；同时调用营销中心完成优惠金额试算，保障库存不超卖、券不超发。
- **下单幂等设计**：请求级「Redis 幂等 Token + **Lua 脚本**原子消费」防重复提交；业务层以「`RedisIdWorker` 生成的全局唯一业务订单号先插后查」兜底，配合乐观锁保证订单状态严格单向流转。
- **订单超时关闭**：下单后发送延迟查询消息（`trade.delay.topic`）异步轮询支付结果，重试次数用尽仍未支付则自动关单；支付成功即更新订单状态并通过 `order.pay` 消息通知学习中心建课。

### 5. 库存中心（pj-stock）

- 基于 Seata **TCC 模式**实现库存 Try / Confirm / Cancel 三段式预扣、确认扣减与回滚释放；
- 通过**事务分支唯一索引**保证幂等，处理**空回滚**（未 Try 先 Cancel 插入占位记录）与**防悬挂**（Try 晚于 Cancel 拒绝），结合乐观锁（`quantity - sold - frozen >= 需求`）保障并发下不超卖。

### 6. 支付中心（pj-pay）

- **微信支付 APIv3 全链路接入**：基于 `wechatpay-apache-httpclient` 构建商户签名客户端，`WechatPayHttpClientBuilder` 自动完成「商户私钥签名 + 平台证书验签」双向认证；`CertificatesManager` 统一管理平台证书下载与刷新，屏蔽 RSA 签名、AES 解密、证书轮换等细节。
- **小程序 JSAPI 支付**：向微信换取 `prepay_id`，基于商户私钥对 `appId + timeStamp + nonceStr + package` 二次签名生成 `paySign`，打通「下单 → 签名 → 调起 wx.requestPayment」完整链路；另支持 NATIVE 扫码支付。
- **回调幂等与安全校验**：`NotificationHandler` 完成验签与 **AES-256-GCM 解密**，遵循「查单 → 金额校验 → COLA 状态机幂等 → 乐观锁更新」严格顺序，避免重复回调导致重复发货。
- **支付状态机**：COLA StateMachine 统一管理支付单 `WAIT_BUYER_PAY → TRADE_SUCCESS / TRADE_CLOSED` 流转。
- **超时关单双保险**：支付单创建后发送 30 分钟延迟消息触发「调微信关单 + 本地补账 + MQ 通知」；XXL-JOB 分片巡检任务兜底扫描超时未支付订单，区分「用户已支付补偿成功」与「订单已关闭补账」场景，杜绝资损。
- **退款**：退款单申请 / 状态流转 / 结果查询，支持部分退款（isSplit），回调幂等处理。

### 7. 用户互动（pj-remark）

- **通用点赞业务**：Redis **Set** 管理点赞记录、**ZSet** 聚合点赞计数；
- 定时任务每 20 秒批量读取增量数据（`ZSet popMin`）并投递 MQ 消息，异步通知业务服务（如学习中心问答）更新冗余点赞数，与 Redis 高并发写路径解耦。

### 8. 课程与题库（pj-course · pj-exam）

- **课程**：三级分类树（增删改、同名校验、递归软删子节点）；课程上 / 下架生命周期；章节目录树（递归差分保存，重算总时长与小节数）；小节绑定练习题目；`RedisIdWorker` 生成分布式 ID；**Caffeine 本地缓存**（30 分钟过期）缓存分类信息，避免高频 Feign 调用。
- **题库**：单选 / 多选 / 判断 / 简答四类题型，题目 + 详情 + 选项事务保存；`question_biz` 通用业务关联表，支持课程目录挂载练习题。

---

## 核心设计要点

| 主题 | 方案 |
|------|------|
| 认证鉴权 | JWT RS256 双令牌；网关本地验签；Refresh 令牌 Redis 存储 + 轮换 + 下线 |
| 全链路上下文 | `user-info` 请求头 + ThreadLocal + Feign 拦截器；`requestId` + MDC 全链路日志 |
| 分布式事务 | Seata AT 全局事务 + TCC 分支事务（库存 / 券），幂等、空回滚、防悬挂 |
| 订单幂等 | Redis + Lua 幂等 Token + 全局唯一订单号「先插后查」+ 乐观锁状态机 |
| 分布式锁 | Redisson `@Lock` 注解 + AOP + SPEL，多锁类型 / 多获取策略 |
| 高并发写 | Redis 缓存合并写请求 + 延迟队列异步落库（学习进度） |
| 领券高并发 | 校验全部走 Redis + MQ 异步落库，DB 乐观锁兜底防超发 |
| 海量榜单 | ZSet 实时排行 + 动态表名分表 + XXL-JOB 分片广播并行持久化 |
| 异步解耦 | RabbitMQ Topic 交换机，统一 `RabbitMqHelper` 与错误重投（`error.topic`） |
| 状态流转 | COLA StateMachine（支付单）+ 订单乐观锁 + 状态枚举 |

---

## RabbitMQ 消息契约

统一由 `pj-common` 的 `MqConstants` 维护，典型 Topic 交换机与消息如下：

| 交换机 | RoutingKey | 消息 | 生产者 → 消费者 | 用途 |
|--------|-----------|------|----------------|------|
| `order.topic` | `order.cart` | `CartUserDTO` | trade → trade | 下单后异步清理购物车 |
| `order.topic` | `order.log` | `OrderLog` | trade → trade | 订单状态日志 |
| `order.topic` | `order.pay` | `OrderBasicDTO` | trade → learning | 支付成功异步建课表 |
| `order.topic` | `order.close` | `PayResultDTO` | pay → （契约） | 关单通知交易 |
| `pay.topic` | `pay.success` | `PayResultDTO` | pay → （契约） | 支付成功异步通知 |
| `pay.topic` | `refund.status.change` | `RefundResultDTO` | pay → （契约） | 退款状态变更 |
| `pay.topic` | `delay.order.query` | `PayTimeoutDTO` | pay 内部 | 30 分钟延迟关单 |
| `trade.delay.topic` | `delay.order.query` | `OrderDelayQueryDTO` | trade 内部 | 延迟轮询支付结果 |
| `promotion.topic` | `coupon.receive` | `UserCouponDTO` | promotion → promotion | 领券异步落库 |
| `learning.topic` | `reply.new` / `sign.in` | 积分消息 | → learning | 互动 / 签到加分 |
| `like.record.topic` | `QA.times.changed` 等 | `LikedTimesDTO` | remark → learning | 点赞数冗余回写 |
| `error.topic` | `error.#` | — | 各服务 | 消费失败消息重投 / 告警 |

---

## 基础设施依赖

以下基础设施为本地开发环境（Docker Compose 部署于 `192.168.150.120`）：

| 组件 | 地址 | 说明 |
|------|------|------|
| Nacos | `192.168.150.120:8848` | 注册中心 + 配置中心（共享配置 + 动态路由 `gateway-routes.json`） |
| MySQL | `192.168.150.120:3306`（root / 1234） | 库：`pj_user`、`pj_course`、`pj_learn`、`pj_exam`、`pj_trade`、`pj_stock`、`pj_promotion`、`pj_remark`、`pj_pay` |
| Redis | `192.168.150.120:6379`（密码 1234） | 缓存 / 幂等 / 分布式锁 / 排行榜 / BitMap |
| RabbitMQ | `192.168.150.120:5672`（vhost `/hmall`，hmall / 123） | 异步解耦消息 |
| XXL-JOB | `http://192.168.150.120:8880/xxl-job-admin`（token `tianji`） | 积分榜单持久化、支付 / 退款巡检 |
| Seata | — | 默认禁用（`enabled: false`），经 Nacos 配置开关 |
| Elasticsearch | `search-service` | 问题检索（外部服务，`SearchClient` 对接） |

---

## 快速开始

### 环境要求

- JDK 11、Maven 3.6+、Docker（基础设施）
- 启动前先部署上述基础设施（Nacos / MySQL / Redis / RabbitMQ）

### 构建

```bash
# 全量构建
mvn clean install -DskipTests

# 单模块 + 依赖模块构建
mvn clean install -pl pj-course -am
```

### 运行

1. 以 `local` Profile 指定本地 Nacos 地址（`192.168.150.120:8848`）；`dev` Profile 用于 Docker 环境（`nacos:8848`）。
2. 建议启动顺序：`pj-gateway`、`pj-auth`、`pj-user` → `pj-course`、`pj-exam` → `pj-learning`、`pj-remark` → `pj-trade`、`pj-stock`、`pj-promotion`、`pj-pay`。

### 接口文档

各服务启动后访问 `http://<host>:<port>/doc.html`（knife4j），如认证服务 `http://localhost:10011/doc.html`。

---

## CI/CD 与部署

- 每个可部署模块内置 `Dockerfile`（`eclipse-temurin:11-jre` 基础镜像，含 JVM 参数调优）与 `Jenkinsfile`。
- **流水线**：`git checkout → mvn package → 构建 Docker 镜像 → 推送阿里云 ACR → 本机 docker run 部署 → 健康检查 → 清理悬空镜像`。
- 服务以容器方式运行于 Docker 网络 `pajamas`，`--restart always` 保障自愈；网关 / 认证等服务以对外端口映射对外暴露。

---

## 测试

当前仅 `pj-course` 模块包含单元测试：

- `CategoryServiceImplTest` — Mockito 服务层测试
- `CategoryControllerTest` — `@WebMvcTest` + MockMvc 控制器测试

```bash
mvn test -pl pj-course
```

---

## 目录结构

```
studyinpj
├── pj-gateway/          # 网关（10010）
├── pj-auth/             # 认证（10011）
├── pj-user/             # 用户（8081）
├── pj-course/           # 课程（8082）        ── src/main/resources/db 含建表 SQL
├── pj-exam/             # 题库（8083）        ── src/main/resources/db/question.sql
├── pj-trade/            # 交易（8084）        ── 含 lua/idempotent.lua
├── pj-stock/            # 库存（8085）        ── src/main/resources/db/stock.sql
├── pj-promotion/        # 营销（8086）
├── pj-remark/           # 点赞互动（8087）
├── pj-pay/              # 支付（8088）聚合模块
│   ├── pj-pay-api/      #   Feign SDK 客户端
│   ├── pj-pay-domain/   #   支付 DTO / 常量
│   └── pj-pay-service/  #   支付业务实现
├── pj-learning/         # 学习（8089）
├── pj-common/           # 公共库（jar）
├── pj-api/              # Feign 客户端 + DTO（jar）
├── job/                 # XXL-JOB 执行日志
├── docs/                # 文档
└── pom.xml              # 父 POM（依赖版本统一管理）
```

---

## License

[MIT License](LICENSE) © 2026 lipengjie
