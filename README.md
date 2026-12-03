# 第一人民医院 · 门诊自助服务与智能导诊系统（SmartTriage）

面向全人群（含老年人、亲子家长与青年患者）的现代化医院门诊自助服务终端系统。集成了 **AI 多轮流式智能导诊**、**高危急症红色拦截**、**高并发防超卖挂号**、**多渠道聚合收银台**、**适老化大字关怀版** 与 **无障碍语音交互**。

---

## 核心架构与技术栈

- **前端**：Vue 3（Composition API + Composables）+ Vite 5 + 原生 CSS 设计系统（无冗余 UI 库依赖，打包产物仅 ~50 KB gzip）
- **后端**：Spring Boot 3.3.5 + Java 17 + MyBatis-Plus + OpenPDF + ONNX Runtime
- **数据与并发**：MySQL 8.0 + Redis（分布式锁 + Lua 原子预扣库存 + 互斥重建防缓存击穿 + `@RateLimit` 接口限流）
- **AI 双引擎**：云端大模型流式推理（OpenAI 兼容接口）+ 本地 Ollama / 内置 ONNX 向量分类器（`bge-small-zh.onnx`）兜底

---

## 核心亮点

1. **AI 智能导诊与医疗安全护栏**
   - 流式多轮对话引导，动态生成症状快捷点选标签，支持推荐科室后 **一键代理锁号**。
   - **高危急症前置拦截**：识别胸痛、呼吸困难、昏迷、抽搐等急危重症关键词，秒级弹出红色急诊绿色通道预警并语音提示。
2. **高并发防超卖与安全防线**
   - 挂号链路采用 **Redis 分布式锁防重 → Redis Lua 预扣号源 → MySQL 原子条件扣减（`available_quota > 0`）+ 乐观锁** 三级防护，退号回滚受 `LEAST(total_quota, available_quota + 1)` 上限保护。
   - 身份证号加密落库与前端脱敏展示；PBKDF2WithHmacSHA256 加盐密码校验；JWT 全链路鉴权与 AOP 限流。
3. **全人群适老化与公共终端隐私保护**
   - **大字关怀版**：顶部一键切换，同步放大全站卡片、字体、图标与按钮触控区。
   - **无障碍语音播报**：集成 Web Speech API，支持登录、急症预警、缴费出票等关键节点语音播报引导。
   - **90s 无操作自动退卡**：公共终端超时倒计时清场，防止上一位患者病历与身份隐私泄露。
4. **完整门诊业务闭环**
   - 涵盖建档绑卡（本人/父母/子女）、当日挂号、未来 7 天预约挂号（含医生搜索）、挂号聚合收银台（医保统筹 60% 拆账 + 微信/支付宝扫码）、取号报到（实时候诊预估 + 院内路线指引）、退号退费、电子病历内嵌 PDF 打印（其中处方缴费单与检验报告明细目前为前端演示 Mock 数据）。

---

## 目录结构

```text
smart-triage/
├── frontend/                   # Vue 3 + Vite 自助终端前端
│   └── src/
│       ├── components/         # 业务视图与弹窗组件（收银台、凭条、登录、超时守护等）
│       ├── composables/        # useTriageChat / useKioskAccessibility 状态抽离
│       └── constants/          # 状态映射、院内路线指引、检验/处方结构
├── src/main/
│   ├── java/com/smarttriage/   # Spring Boot 后端（Controller / Service / Mapper / Config）
│   └── resources/
│       ├── application.yml     # 主配置文件
│       ├── application-local.yml.example  # 本地密钥配置模板
│       └── model/              # 内置轻量级 ONNX 向量分诊模型 (22.9 MB)
├── sql/
│   ├── schema.sql              # 8 张核心业务表建表语句
│   └── data.sql                # 科室、医生、未来排班与测试账号初始化数据
├── ai-training/                # 微调语料与本地模型训练/导出脚本
└── scripts/dev.mjs             # 一键同时启动前后端开发服务
```

---

## 快速启动指南（克隆后 4 步运行）

### 1. 准备基础环境
- **JDK 17+**、**Maven 3.8+**
- **Node.js 18+**
- **MySQL 8.0**、**Redis**（Windows 可使用 Memurai）

### 2. 初始化数据库
在本地 MySQL 中创建数据库并导入表结构与初始数据：
```sql
CREATE DATABASE IF NOT EXISTS smart_triage DEFAULT CHARACTER SET utf8mb4;
```
依次执行：
1. `sql/schema.sql`
2. `sql/data.sql`

### 3. 配置本地密钥
将模板文件复制为本地生效配置（该文件已在 `.gitignore` 中排除，不会泄露到 Git）：
```bash
cp src/main/resources/application-local.yml.example src/main/resources/application-local.yml
```
打开 `src/main/resources/application-local.yml`，填入你的 MySQL 密码（默认 `123456`）以及任意 OpenAI 兼容大模型 API Key（如智谱 GLM / DeepSeek）。

> 也可不新建文件，直接在终端设置环境变量 `AI_BASE_URL`、`AI_API_KEY`、`AI_MODEL`、`MYSQL_PASSWORD`。

### 4. 安装依赖并一键启动
```bash
# 安装前端依赖
cd frontend && npm install && cd ..

# 根目录一键启动（同时拉起 MySQL/Redis 检查、Spring Boot 8080 与 Vite 5173）
npm run dev
```

启动完成后浏览器访问：`http://localhost:5173`（建议优先使用 **Edge / Chrome** 以体验完整语音交互与 PDF 内嵌打印预览）。

- **测试账号**：身份证 `430102199501011234`（张三，家庭成员含李秀英、张小宝），或手机号 `13800138000` / 密码 `123456`。
- **后端接口文档**：`http://localhost:8080/swagger-ui.html`
