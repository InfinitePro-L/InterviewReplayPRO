# 压测结果（2026-12-26）

## 环境

- 单机 Windows，全部服务本机运行：Gateway(8088) → api-service(8080) → RocketMQ(9876/10911) → worker-service(8081)，MySQL 8 + Redis 7 + Nacos 2.5.1 + MinIO + Whisper 均在本地
- 压测脚本：`scripts/loadtest.py`（Python 标准库，24 并发线程，持续 10 秒，每个请求新建连接）
- 鉴权：真实 JWT（`demo` 账号登录后携带 Bearer Token），请求全部经过网关转发

## 结果

| 场景 | 并发 | 总请求数 | QPS | 平均延迟 | P50 | P95 | P99 | 状态码 |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :--- |
| 缓存命中读 `GET /api/v1/interviews/40/transcript` | 24 | 15,914 | **1,591** | 15.0 ms | 14.2 ms | 22.6 ms | 33.1 ms | 全部 200 |
| 数据库读 `GET /api/v1/interviews?page=1&size=10` | 24 | 13,392 | **1,339** | 17.9 ms | 17.2 ms | 25.6 ms | 33.2 ms | 全部 200 |

## 入口限流验证

连续 20 次 `POST /api/v1/interviews/40/jobs/retry`（正常业务返回 409 INVALID_STATE）：

- 409（放行）：**10** 次
- 429（令牌桶耗尽拒绝）：**10** 次

与配置 `ANALYSIS_RL_INGRESS_CAPACITY=10`、`ANALYSIS_RL_INGRESS_REFILL_PER_SEC=2.0` 一致（Lua 令牌桶，Redis TIME 取时，原子扣减）。

## 说明与口径

- 延迟包含 Python 客户端开销（每请求新建 TCP 连接、urllib 解析），实际服务端处理耗时低于表中数值。
- 缓存命中与数据库读差距不大，是因为本地 MySQL 单表数据量小（几十条面试记录）、且两者都经过网关 + JWT 校验 + Redis/MySQL 本地回环；在数据量增长或高并发下缓存层优势才会明显拉开。
- 压测全程无 5xx、无连接失败，网关负载均衡与 Nacos 服务发现工作正常。
