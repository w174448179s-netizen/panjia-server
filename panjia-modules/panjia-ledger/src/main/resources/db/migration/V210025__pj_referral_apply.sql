-- ============================================================================
-- 天街地产需求（模块三）：老客户推荐奖（新增支出项）
-- F-020 推荐奖发起 / F-021 推荐奖作废
-- 审批流：referral_apply（推荐奖审批）、referral_void（推荐奖作废审批）
-- ID 段：菜单 1761400000000002551~2556；流程 1762400000000001301/1401；
--        科目 1761500000000000216
-- ============================================================================

BEGIN;

-- ---------- 一、老客户推荐奖单 ----------
CREATE TABLE IF NOT EXISTS pj_referral_apply (
    id                      BIGINT        PRIMARY KEY,
    apply_no                VARCHAR(40)   NOT NULL,
    applicant_id            BIGINT        NOT NULL,
    dept_id                 BIGINT        NOT NULL,
    contract_no             VARCHAR(80)   NOT NULL,
    total_amount            NUMERIC(18,2) NOT NULL DEFAULT 0,
    payee_name              VARCHAR(200),
    payee_account_no        VARCHAR(100),
    payee_bank              VARCHAR(200),
    receiver_type           VARCHAR(20)   NOT NULL DEFAULT 'OTHER',
    payment_node_type       VARCHAR(20)   NOT NULL DEFAULT 'TIME',
    payment_node_time       TIMESTAMP,
    node_reached_time       TIMESTAMP,
    new_sign_amount         NUMERIC(18,2),
    new_sign_date           DATE,
    new_sign_dept_id        BIGINT,
    payment_account_type    VARCHAR(10),
    payment_time            TIMESTAMP,
    transaction_serial_no   VARCHAR(80),
    voucher_oss_ids         VARCHAR(2000),
    receipt_oss_ids         VARCHAR(2000),
    receipt_time            TIMESTAMP,
    status                  VARCHAR(20)   NOT NULL DEFAULT 'SUBMITTED',
    process_instance_id     VARCHAR(64),
    approver_id             BIGINT,
    approve_time            TIMESTAMP,
    remark                  VARCHAR(500),
    status_before_void      VARCHAR(20),
    void_reason             VARCHAR(500),
    void_applicant_id       BIGINT,
    void_process_instance_id VARCHAR(64),
    void_time               TIMESTAMP,
    create_time             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_referral_apply_no ON pj_referral_apply(apply_no);
CREATE INDEX IF NOT EXISTS idx_referral_status ON pj_referral_apply(status, create_time);
CREATE INDEX IF NOT EXISTS idx_referral_dept ON pj_referral_apply(dept_id);
CREATE INDEX IF NOT EXISTS idx_referral_contract ON pj_referral_apply(contract_no);
CREATE INDEX IF NOT EXISTS idx_referral_serial ON pj_referral_apply(transaction_serial_no);

COMMENT ON TABLE pj_referral_apply IS '老客户推荐奖申请（支出项，不计入成本 BR-003）';
COMMENT ON COLUMN pj_referral_apply.status IS 'SUBMITTED/WAIT_PAY_NODE/APPROVED/PAID/REJECTED/CANCELLED/VOID_SUBMITTED/VOIDED';
COMMENT ON COLUMN pj_referral_apply.receiver_type IS 'STORE_MANAGER=转给店长（需店长上传转账记录）/ OTHER=其他';
COMMENT ON COLUMN pj_referral_apply.payment_node_type IS 'TIME=指定时间 / COMMISSION=结佣审批通过节点';
COMMENT ON COLUMN pj_referral_apply.payment_account_type IS 'CORP=对公账户 / CCB=建行私卡（总监审核时选择）';
COMMENT ON COLUMN pj_referral_apply.new_sign_amount IS '合同不在新签业绩时补录的新签业绩金额';
COMMENT ON COLUMN pj_referral_apply.transaction_serial_no IS '出纳转账交易流水号（对公流水自动匹配依据）';

-- ---------- 二、推荐奖收支科目（展示项，不计入成本 BR-003） ----------
INSERT INTO pj_ledger_subject (id, direction, parent_id, subject_code, subject_name, level, sort_order,
                               data_source, status, remark, create_time, update_time)
SELECT 1761500000000000216, 'EXPENSE', 1761500000000000201, 'REFERRAL01', '老客户推荐奖', 2, 15,
       'REFERRAL', '0', '老客户推荐奖（BR-003 不计入成本，仅展示）', now(), now()
WHERE NOT EXISTS (SELECT 1 FROM pj_ledger_subject WHERE id = 1761500000000000216);

-- ---------- 三、推荐奖 / 作废审批流程 ----------
-- referral_apply：开始 → 申请人(${initiator}) → 总监审批(role:1761300000000000010) → 结束
INSERT INTO flow_definition (id, flow_code, flow_name, model_value, category, "version", is_publish,
                            form_custom, form_path, activity_status, listener_type, listener_path, ext,
                            create_time, create_by, update_time, update_by, del_flag, tenant_id)
SELECT 1762400000000001301, 'referral_apply', '老客户推荐奖审批', 'CLASSICS', '1762300000000000200', '1', 1,
       'N', '/ledger/referral', 1, NULL, NULL, NULL,
       NOW(), '1761100000000000001', NULL, NULL, '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_definition WHERE flow_code = 'referral_apply');

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001310, 0, 1762400000000001301, 'rfa_start', '开始', NULL, '0.000',
       '200,200|200,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001310);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001311, 1, 1762400000000001301, 'rfa_applicant', '申请人', '${initiator}', '0.000',
       '360,200|360,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,file,copy"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001311);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001312, 1, 1762400000000001301, 'rfa_director', '总监审核', 'role:1761300000000000010', '0.000',
       '540,200|540,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,copy,transfer,trust,file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001312);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001313, 2, 1762400000000001301, 'rfa_end', '结束', NULL, '0.000',
       '760,200|760,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001313);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001320, 1762400000000001301, 'rfa_start',     0, 'rfa_applicant', 1, NULL,     'PASS',   NULL, '220,200;310,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001320);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001321, 1762400000000001301, 'rfa_applicant', 1, 'rfa_director',  1, NULL,     'PASS',   NULL, '410,200;490,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001321);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001323, 1762400000000001301, 'rfa_director',  1, 'rfa_end',       2, '审批通过', 'PASS',   NULL, '590,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001323);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001324, 1762400000000001301, 'rfa_director',  1, 'rfa_applicant', 1, '驳回',     'REJECT', NULL, '540,320;360,320', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001324);

-- referral_void：开始 → 申请人(${initiator}) → 总监审批(role:1761300000000000010) → 结束
INSERT INTO flow_definition (id, flow_code, flow_name, model_value, category, "version", is_publish,
                            form_custom, form_path, activity_status, listener_type, listener_path, ext,
                            create_time, create_by, update_time, update_by, del_flag, tenant_id)
SELECT 1762400000000001401, 'referral_void', '老客户推荐奖作废审批', 'CLASSICS', '1762300000000000200', '1', 1,
       'N', '/ledger/referral', 1, NULL, NULL, NULL,
       NOW(), '1761100000000000001', NULL, NULL, '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_definition WHERE flow_code = 'referral_void');

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001410, 0, 1762400000000001401, 'rfv_start', '开始', NULL, '0.000',
       '200,200|200,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001410);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001411, 1, 1762400000000001401, 'rfv_applicant', '申请人', '${initiator}', '0.000',
       '360,200|360,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,file,copy"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001411);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001412, 1, 1762400000000001401, 'rfv_director', '总监审核', 'role:1761300000000000010', '0.000',
       '540,200|540,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,copy,transfer,trust,file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001412);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001413, 2, 1762400000000001401, 'rfv_end', '结束', NULL, '0.000',
       '760,200|760,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001413);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001420, 1762400000000001401, 'rfv_start',     0, 'rfv_applicant', 1, NULL,     'PASS',   NULL, '220,200;310,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001420);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001421, 1762400000000001401, 'rfv_applicant', 1, 'rfv_director',  1, NULL,     'PASS',   NULL, '410,200;490,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001421);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001423, 1762400000000001401, 'rfv_director',  1, 'rfv_end',       2, '审批通过', 'PASS',   NULL, '590,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001423);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001424, 1762400000000001401, 'rfv_director',  1, 'rfv_applicant', 1, '驳回',     'REJECT', NULL, '540,320;360,320', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001424);

-- ---------- 四、菜单与权限 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002551, '老客户推荐奖', 1761400000000002400, 7, 'referral', 'ledger/referral/index', NULL,
       'N', 'Y', 'C', '0', '0', 'ledger:referral:list', 'star', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '老客户推荐奖（发起/总监审核/出纳转账/店长回执/作废）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002551);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT v.*
FROM (VALUES
    (1761400000000002552, '发起推荐奖', 1761400000000002551, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:referral:add', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002553, '总监审核', 1761400000000002551, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:referral:audit', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002554, '确认转账', 1761400000000002551, 3, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:referral:pay', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002555, '作废推荐奖', 1761400000000002551, 4, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:referral:void', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002556, '上传转账记录', 1761400000000002551, 5, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:referral:receipt', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, '')
) AS v(menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
       is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
       create_by, create_time, update_by, update_time, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.menu_id = v.menu_id);

-- 角色授权：超管/总监/财务 全量
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM (VALUES
    (1761300000000000001::BIGINT), (1761300000000000010::BIGINT), (1761300000000000012::BIGINT)
) AS r(role_id)
CROSS JOIN (VALUES
    (1761400000000002551::BIGINT), (1761400000000002552::BIGINT), (1761400000000002553::BIGINT),
    (1761400000000002554::BIGINT), (1761400000000002555::BIGINT), (1761400000000002556::BIGINT)
) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
);

-- 店长：发起 + 作废 + 上传转账记录（数据范围限本店）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000011, m.menu_id
FROM (VALUES
    (1761400000000002551::BIGINT), (1761400000000002552::BIGINT),
    (1761400000000002555::BIGINT), (1761400000000002556::BIGINT)
) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = 1761300000000000011 AND rm.menu_id = m.menu_id
);

COMMIT;
