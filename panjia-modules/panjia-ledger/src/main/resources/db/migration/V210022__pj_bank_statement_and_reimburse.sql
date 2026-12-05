-- ============================================================================
-- 天街地产需求（模块一、模块二）：银行流水导入与匹配 + 报销管理
-- 模块一：对公账户流水（F-001）、建行私卡流水（F-002）、流水-业务匹配（F-003）
-- 模块二：报销发起（F-010）、报销作废（F-011）
-- 审批流：reimb_apply（报销审批）、reimb_void（报销作废审批）
-- ID 段：菜单 1761400000000002540~2550；流程 1762400000000001101~1224
-- ============================================================================

BEGIN;

-- ---------- 一、流水导入批次 ----------
CREATE TABLE IF NOT EXISTS pj_bank_import_batch (
    id            BIGINT       PRIMARY KEY,
    bank_type     VARCHAR(10)  NOT NULL,
    file_name     VARCHAR(255),
    total_rows    INT          DEFAULT 0,
    success_rows  INT          DEFAULT 0,
    fail_rows     INT          DEFAULT 0,
    status        VARCHAR(20)  NOT NULL DEFAULT 'DONE',
    error_msg     TEXT,
    operator_id   BIGINT,
    create_time   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finish_time   TIMESTAMP
);

COMMENT ON TABLE pj_bank_import_batch IS '银行流水导入批次（CORP=对公账户 / CCB=建行私卡）';

-- ---------- 二、对公账户流水 ----------
CREATE TABLE IF NOT EXISTS pj_bank_corp_statement (
    id               BIGINT        PRIMARY KEY,
    statement_no     VARCHAR(80)   NOT NULL,
    store_dept_id    BIGINT,
    store_name       VARCHAR(100),
    transaction_time TIMESTAMP     NOT NULL,
    period           VARCHAR(7),
    category         VARCHAR(100),
    summary          VARCHAR(500),
    income_amount    NUMERIC(18,2) DEFAULT 0,
    expense_amount   NUMERIC(18,2) DEFAULT 0,
    balance_amount   NUMERIC(18,2),
    remark           VARCHAR(500),
    match_status     VARCHAR(20)   NOT NULL DEFAULT 'UNMATCHED',
    match_biz_type   VARCHAR(30),
    match_biz_id     BIGINT,
    match_time       TIMESTAMP,
    batch_id         BIGINT,
    raw_row_no       INT,
    create_time      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_bank_corp_statement_no ON pj_bank_corp_statement(statement_no);
CREATE INDEX IF NOT EXISTS idx_bank_corp_period ON pj_bank_corp_statement(period, match_status);
CREATE INDEX IF NOT EXISTS idx_bank_corp_store ON pj_bank_corp_statement(store_dept_id);
CREATE INDEX IF NOT EXISTS idx_bank_corp_biz ON pj_bank_corp_statement(match_biz_type, match_biz_id);

COMMENT ON TABLE pj_bank_corp_statement IS '对公账户流水（民生银行，交易流水号唯一识别）';
COMMENT ON COLUMN pj_bank_corp_statement.match_status IS 'UNMATCHED/MATCHED/IGNORED';
COMMENT ON COLUMN pj_bank_corp_statement.match_biz_type IS 'REIMBURSE/REFERRAL/SALARY/SOCIAL/TAX/OTHER';

-- ---------- 三、建行私卡流水 ----------
CREATE TABLE IF NOT EXISTS pj_bank_ccb_statement (
    id                    BIGINT        PRIMARY KEY,
    serial_no             VARCHAR(40)   NOT NULL,
    dedup_key             VARCHAR(200)  NOT NULL,
    book_date             DATE,
    transaction_time      TIMESTAMP,
    period                VARCHAR(7),
    expense_amount        NUMERIC(18,2) DEFAULT 0,
    income_amount         NUMERIC(18,2) DEFAULT 0,
    balance_amount        NUMERIC(18,2),
    currency              VARCHAR(20),
    summary               VARCHAR(500),
    counterparty_account  VARCHAR(100),
    counterparty_name     VARCHAR(200),
    location              VARCHAR(200),
    fee_flag              BOOLEAN       NOT NULL DEFAULT FALSE,
    fee_of_serial_no      VARCHAR(40),
    match_status          VARCHAR(20)   NOT NULL DEFAULT 'UNMATCHED',
    match_biz_type        VARCHAR(30),
    match_biz_id          BIGINT,
    match_time            TIMESTAMP,
    batch_id              BIGINT,
    raw_row_no            INT,
    create_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_bank_ccb_serial_no ON pj_bank_ccb_statement(serial_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_bank_ccb_dedup ON pj_bank_ccb_statement(dedup_key);
CREATE INDEX IF NOT EXISTS idx_bank_ccb_period ON pj_bank_ccb_statement(period, match_status);
CREATE INDEX IF NOT EXISTS idx_bank_ccb_fee ON pj_bank_ccb_statement(fee_of_serial_no);
CREATE INDEX IF NOT EXISTS idx_bank_ccb_biz ON pj_bank_ccb_statement(match_biz_type, match_biz_id);

COMMENT ON TABLE pj_bank_ccb_statement IS '建行私卡流水（无交易流水号，导入时生成建行记账流水号 JH-yyyyMMdd-seq）';
COMMENT ON COLUMN pj_bank_ccb_statement.fee_flag IS '手续费/收费行（BR-004 并入对应转账成本）';
COMMENT ON COLUMN pj_bank_ccb_statement.fee_of_serial_no IS '手续费关联的目标转账流水号';

-- ---------- 四、报销单 ----------
CREATE TABLE IF NOT EXISTS pj_reimburse_apply (
    id                    BIGINT        PRIMARY KEY,
    apply_no              VARCHAR(40)   NOT NULL,
    applicant_id          BIGINT        NOT NULL,
    dept_id               BIGINT        NOT NULL,
    total_amount          NUMERIC(18,2) NOT NULL DEFAULT 0,
    payee_name            VARCHAR(200),
    payee_account_no      VARCHAR(100),
    payee_bank            VARCHAR(200),
    payment_account_type  VARCHAR(10),
    payment_time          TIMESTAMP,
    transaction_serial_no VARCHAR(80),
    voucher_oss_ids       VARCHAR(1000),
    status                VARCHAR(20)   NOT NULL DEFAULT 'SUBMITTED',
    process_instance_id   VARCHAR(64),
    approver_id           BIGINT,
    approve_time          TIMESTAMP,
    remark                VARCHAR(500),
    status_before_void    VARCHAR(20),
    void_reason           VARCHAR(500),
    void_applicant_id     BIGINT,
    void_process_instance_id VARCHAR(64),
    void_time             TIMESTAMP,
    create_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_reimburse_apply_no ON pj_reimburse_apply(apply_no);
CREATE INDEX IF NOT EXISTS idx_reimburse_status ON pj_reimburse_apply(status, create_time);
CREATE INDEX IF NOT EXISTS idx_reimburse_dept ON pj_reimburse_apply(dept_id);
CREATE INDEX IF NOT EXISTS idx_reimburse_serial ON pj_reimburse_apply(transaction_serial_no);

COMMENT ON TABLE pj_reimburse_apply IS '报销单（支出，计入部门收支成本 BR-002）';
COMMENT ON COLUMN pj_reimburse_apply.status IS 'SUBMITTED/APPROVED/PAID/REJECTED/CANCELLED/VOID_SUBMITTED/VOIDED';
COMMENT ON COLUMN pj_reimburse_apply.payment_account_type IS 'CORP=对公账户 / CCB=建行私卡';
COMMENT ON COLUMN pj_reimburse_apply.transaction_serial_no IS '出纳转账交易流水号（对公流水自动匹配依据）';

-- ---------- 五、报销明细（科目 × 承担店组） ----------
CREATE TABLE IF NOT EXISTS pj_reimburse_item (
    id         BIGINT        PRIMARY KEY,
    apply_id   BIGINT        NOT NULL,
    subject_id BIGINT        NOT NULL,
    dept_id    BIGINT        NOT NULL,
    amount     NUMERIC(18,2) NOT NULL DEFAULT 0,
    sort_order INT           DEFAULT 0,
    remark     VARCHAR(200)
);

CREATE INDEX IF NOT EXISTS idx_reimburse_item_apply ON pj_reimburse_item(apply_id);
CREATE INDEX IF NOT EXISTS idx_reimburse_item_dept ON pj_reimburse_item(dept_id, subject_id);

COMMENT ON TABLE pj_reimburse_item IS '报销明细：每个科目金额按承担店组均摊落账';

-- ---------- 六、报销 / 作废审批流程 ----------
-- reimb_apply：开始 → 申请人(${initiator}) → 总监审批(role:1761300000000000010) → 结束
-- reimb_void ：开始 → 申请人(${initiator}) → 总监审批(role:1761300000000000010) → 结束
INSERT INTO flow_definition (id, flow_code, flow_name, model_value, category, "version", is_publish,
                            form_custom, form_path, activity_status, listener_type, listener_path, ext,
                            create_time, create_by, update_time, update_by, del_flag, tenant_id)
SELECT 1762400000000001101, 'reimb_apply', '报销审批', 'CLASSICS', '1762300000000000200', '1', 1,
       'N', '/ledger/reimburse', 1, NULL, NULL, NULL,
       NOW(), '1761100000000000001', NULL, NULL, '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_definition WHERE flow_code = 'reimb_apply');

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001110, 0, 1762400000000001101, 'rbi_start', '开始', NULL, '0.000',
       '200,200|200,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001110);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001111, 1, 1762400000000001101, 'rbi_applicant', '申请人', '${initiator}', '0.000',
       '360,200|360,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,file,copy"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001111);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001112, 1, 1762400000000001101, 'rbi_director', '总监审核', 'role:1761300000000000010', '0.000',
       '540,200|540,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,copy,transfer,trust,file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001112);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001113, 2, 1762400000000001101, 'rbi_end', '结束', NULL, '0.000',
       '760,200|760,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001113);

-- 注意：部分环境（如从生产还原的库）flow_skip / sys_menu 未保留主键或唯一索引，
-- 不能用 ON CONFLICT (id) 做幂等，这里统一改为 WHERE NOT EXISTS。
INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001120, 1762400000000001101, 'rbi_start',     0, 'rbi_applicant', 1, NULL,     'PASS',   NULL, '220,200;310,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001120);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001121, 1762400000000001101, 'rbi_applicant', 1, 'rbi_director',  1, NULL,     'PASS',   NULL, '410,200;490,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001121);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001123, 1762400000000001101, 'rbi_director',  1, 'rbi_end',       2, '审批通过', 'PASS',   NULL, '590,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001123);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001124, 1762400000000001101, 'rbi_director',  1, 'rbi_applicant', 1, '驳回',     'REJECT', NULL, '540,320;360,320', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001124);

INSERT INTO flow_definition (id, flow_code, flow_name, model_value, category, "version", is_publish,
                            form_custom, form_path, activity_status, listener_type, listener_path, ext,
                            create_time, create_by, update_time, update_by, del_flag, tenant_id)
SELECT 1762400000000001201, 'reimb_void', '报销作废审批', 'CLASSICS', '1762300000000000200', '1', 1,
       'N', '/ledger/reimburse', 1, NULL, NULL, NULL,
       NOW(), '1761100000000000001', NULL, NULL, '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_definition WHERE flow_code = 'reimb_void');

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001210, 0, 1762400000000001201, 'rbv_start', '开始', NULL, '0.000',
       '200,200|200,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001210);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001211, 1, 1762400000000001201, 'rbv_applicant', '申请人', '${initiator}', '0.000',
       '360,200|360,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,file,copy"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001211);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001212, 1, 1762400000000001201, 'rbv_director', '总监审核', 'role:1761300000000000010', '0.000',
       '540,200|540,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,copy,transfer,trust,file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001212);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001213, 2, 1762400000000001201, 'rbv_end', '结束', NULL, '0.000',
       '760,200|760,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001213);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001220, 1762400000000001201, 'rbv_start',     0, 'rbv_applicant', 1, NULL,     'PASS',   NULL, '220,200;310,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001220);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001221, 1762400000000001201, 'rbv_applicant', 1, 'rbv_director',  1, NULL,     'PASS',   NULL, '410,200;490,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001221);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001223, 1762400000000001201, 'rbv_director',  1, 'rbv_end',       2, '审批通过', 'PASS',   NULL, '590,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001223);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001224, 1762400000000001201, 'rbv_director',  1, 'rbv_applicant', 1, '驳回',     'REJECT', NULL, '540,320;360,320', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001224);

-- ---------- 七、菜单与权限 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002540, '报销管理', 1761400000000002400, 4, 'reimburse', 'ledger/reimburse/index', NULL,
       'N', 'Y', 'C', '0', '0', 'ledger:reimburse:list', 'money', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '报销管理（发起/总监审核/出纳转账/作废）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002540);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002541, '对公流水', 1761400000000002400, 5, 'bankCorp', 'ledger/bankCorp/index', NULL,
       'N', 'Y', 'C', '0', '0', 'ledger:bank:list', 'list', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '对公账户流水导入与匹配'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002541);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002542, '建行流水', 1761400000000002400, 6, 'bankCcb', 'ledger/bankCcb/index', NULL,
       'N', 'Y', 'C', '0', '0', 'ledger:bank:list', 'list', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '建行私卡流水导入与匹配'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002542);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT v.*
FROM (VALUES
    (1761400000000002543, '发起报销', 1761400000000002540, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:reimburse:add', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002544, '确认转账', 1761400000000002540, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:reimburse:pay', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002545, '作废报销', 1761400000000002540, 3, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:reimburse:void', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002546, '导入对公流水', 1761400000000002541, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:bank:import', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002547, '匹配对公流水', 1761400000000002541, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:bank:match', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002548, '导入建行流水', 1761400000000002542, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:bank:import', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002549, '匹配建行流水', 1761400000000002542, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:bank:match', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002550, '关联手续费', 1761400000000002542, 3, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:bank:fee', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, '')
) AS v(menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
       is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
       create_by, create_time, update_by, update_time, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.menu_id = v.menu_id);

-- 角色授权：超管/总监/财务 全量；店长仅报销（本店数据）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM (VALUES
    (1761300000000000001::BIGINT), (1761300000000000010::BIGINT), (1761300000000000012::BIGINT)
) AS r(role_id)
CROSS JOIN (VALUES
    (1761400000000002540::BIGINT), (1761400000000002541::BIGINT), (1761400000000002542::BIGINT),
    (1761400000000002543::BIGINT), (1761400000000002544::BIGINT), (1761400000000002545::BIGINT),
    (1761400000000002546::BIGINT), (1761400000000002547::BIGINT), (1761400000000002548::BIGINT),
    (1761400000000002549::BIGINT), (1761400000000002550::BIGINT)
) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000011, m.menu_id
FROM (VALUES (1761400000000002540::BIGINT), (1761400000000002543::BIGINT), (1761400000000002545::BIGINT)) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 1761300000000000011 AND rm.menu_id = m.menu_id
);

COMMIT;
