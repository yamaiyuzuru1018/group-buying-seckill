# 电商团购秒杀平台

技术栈：Spring Boot 3、Vue 3、MySQL、Redis、Sa-Token。实现商品、团购活动、秒杀下单、库存扣减、订单、限购校验、活动状态定时更新和线程池任务。

## 启动

准备 JDK 17、Maven、MySQL 8 和 Redis。默认连接 MySQL `localhost:3306`（root/123456）与 Redis `localhost:6379`，可通过 DB_URL、DB_USER、DB_PASSWORD、REDIS_HOST、REDIS_PORT 调整。进入本目录执行 `mvn spring-boot:run`，访问 <http://localhost:8100>。Vue 3 从 CDN 加载，浏览器需能访问 unpkg。

首次打开活动大厅，填写用户名和至少 4 位密码即可创建演示账号。管理员演示入口可添加商品和活动；生产环境应配置管理员权限。订单目前为待支付演示记录，没有连接真实支付。

详见 [设计文档](设计文档.md) 和 [操作说明](操作说明.md)。
