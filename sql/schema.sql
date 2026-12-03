-- 医路通（SmartTriage）核心数据库表结构（MySQL 8.0）
CREATE DATABASE IF NOT EXISTS smart_triage DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE smart_triage;

-- 1. 账号表
CREATE TABLE IF NOT EXISTS sys_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    phone         VARCHAR(20)  NOT NULL COMMENT '手机号',
    password_hash VARCHAR(128) NOT NULL COMMENT '加盐密码哈希',
    role          VARCHAR(16)  NOT NULL DEFAULT 'PATIENT' COMMENT '角色: PATIENT / ADMIN',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_phone (phone)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账号表';

-- 2. 就诊人表
CREATE TABLE IF NOT EXISTS patient (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    user_id     BIGINT      NOT NULL COMMENT '所属账号ID',
    name        VARCHAR(32) NOT NULL COMMENT '姓名',
    id_card     VARCHAR(64) NOT NULL COMMENT '身份证号(入库加密/展示脱敏)',
    gender      TINYINT     NOT NULL DEFAULT 1 COMMENT '性别: 1男 2女',
    age         INT         NOT NULL COMMENT '年龄',
    relation    VARCHAR(16) NOT NULL DEFAULT 'SELF' COMMENT '关系: SELF/SPOUSE/CHILD/PARENT',
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_user_id (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='就诊人表';

-- 3. 科室表
CREATE TABLE IF NOT EXISTS department (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    name            VARCHAR(64)  NOT NULL COMMENT '科室名称',
    category        VARCHAR(32)  NOT NULL COMMENT '大类(内科/外科/专科等)',
    description     VARCHAR(512) NOT NULL COMMENT '科室职责简介',
    common_symptoms VARCHAR(512) NOT NULL COMMENT '常见对应症状(供导诊检索)',
    location        VARCHAR(128) NOT NULL COMMENT '诊区位置',
    PRIMARY KEY (id),
    UNIQUE KEY uk_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='科室表';

-- 4. 医生表
CREATE TABLE IF NOT EXISTS doctor (
    id        BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    dept_id   BIGINT         NOT NULL COMMENT '所属科室ID',
    name      VARCHAR(32)    NOT NULL COMMENT '医生姓名',
    title     VARCHAR(32)    NOT NULL COMMENT '职称(主任医师/副主任医师/主治医师)',
    specialty VARCHAR(256)   NOT NULL COMMENT '擅长方向',
    fee       DECIMAL(10, 2) NOT NULL COMMENT '挂号费(元)',
    status    TINYINT        NOT NULL DEFAULT 1 COMMENT '状态: 1在职 0停诊',
    PRIMARY KEY (id),
    KEY idx_dept_id (dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='医生表';

-- 5. 排班与号源表
CREATE TABLE IF NOT EXISTS schedule (
    id              BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    doctor_id       BIGINT      NOT NULL COMMENT '医生ID',
    dept_id         BIGINT      NOT NULL COMMENT '科室ID',
    work_date       DATE        NOT NULL COMMENT '出诊日期',
    time_slot       VARCHAR(8)  NOT NULL COMMENT '时段: AM / PM',
    total_quota     INT         NOT NULL COMMENT '总号源',
    available_quota INT         NOT NULL COMMENT '剩余号源',
    version         INT         NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    status          TINYINT     NOT NULL DEFAULT 1 COMMENT '状态: 1正常放号 0停诊',
    PRIMARY KEY (id),
    UNIQUE KEY uk_doctor_date_slot (doctor_id, work_date, time_slot),
    KEY idx_dept_date (dept_id, work_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='排班与号源表';

-- 6. 挂号订单表 (status: 0-PENDING_PAY, 1-PAID, 2-COMPLETED, 3-CANCELLED, 4-TIMEOUT_CLOSED)
CREATE TABLE IF NOT EXISTS appointment_order (
    id          BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    order_no    VARCHAR(32)    NOT NULL COMMENT '订单编号',
    user_id     BIGINT         NOT NULL COMMENT '下单账号ID',
    patient_id  BIGINT         NOT NULL COMMENT '就诊人ID',
    schedule_id BIGINT         NOT NULL COMMENT '排班ID',
    dept_id     BIGINT         NOT NULL COMMENT '科室ID',
    doctor_id   BIGINT         NOT NULL COMMENT '医生ID',
    work_date   DATE           NOT NULL COMMENT '就诊日期(冗余用于同日同时段同科室防重)',
    time_slot   VARCHAR(8)     NOT NULL COMMENT '就诊时段: AM / PM',
    fee         DECIMAL(10, 2) NOT NULL COMMENT '挂号费用',
    queue_no    INT            DEFAULT NULL COMMENT '就诊序号(支付后分配)',
    status      TINYINT        NOT NULL DEFAULT 0 COMMENT '订单状态: 0待支付 1已支付 2已就诊 3已退号 4超时关闭',
    expire_time DATETIME       NOT NULL COMMENT '支付过期时间(下单+15分钟)',
    paid_at     DATETIME       DEFAULT NULL COMMENT '支付时间',
    created_at  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    -- 仅有效订单(0/1/2)生成防重键，退号或超时关闭后置 NULL 允许重新挂号
    active_lock_key VARCHAR(64) GENERATED ALWAYS AS (
        CASE WHEN status IN (0, 1, 2)
             THEN CONCAT(patient_id, '_', dept_id, '_', work_date, '_', time_slot)
             ELSE NULL
        END
    ) STORED COMMENT '有效单防重生成列',
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_no (order_no),
    UNIQUE KEY uk_active_patient_dept_slot (active_lock_key),
    KEY idx_user_status (user_id, status),
    KEY idx_status_expire (status, expire_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='挂号订单表';

-- 7. 电子病历表
CREATE TABLE IF NOT EXISTS medical_record (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    order_id        BIGINT        NOT NULL COMMENT '关联挂号订单ID',
    patient_id      BIGINT        NOT NULL COMMENT '就诊人ID',
    doctor_id       BIGINT        NOT NULL COMMENT '接诊医生ID',
    chief_complaint VARCHAR(512)  NOT NULL COMMENT '主诉',
    diagnosis       VARCHAR(512)  NOT NULL COMMENT '临床诊断',
    advice          VARCHAR(1024) NOT NULL COMMENT '医嘱建议',
    created_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_id (order_id),
    KEY idx_patient_id (patient_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子病历表';

-- 8. AI 导诊会话表
CREATE TABLE IF NOT EXISTS chat_message (
    id               BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    session_id       VARCHAR(64) NOT NULL COMMENT '会话ID',
    user_id          BIGINT      NOT NULL COMMENT '用户ID',
    role             VARCHAR(16) NOT NULL COMMENT '角色: USER / ASSISTANT',
    content          TEXT        NOT NULL COMMENT '消息内容',
    recommended_dept VARCHAR(64) DEFAULT NULL COMMENT 'AI推荐科室名称',
    created_at       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_session_created (session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI导诊会话表';
