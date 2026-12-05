-- ============================================================================
-- 天街地产需求（模块四）：收支信息管理
-- F-030 收支自动复核 / F-032 核对审核流（出纳提交 → 总监批量审核）
-- F-031 明细钻取、F-033 房租按月分摊由报表接口与汇总 SQL 实现，无需建表
-- ID 段：菜单 1761400000000002560~2563
-- ============================================================================

BEGIN;

-- ---------- 一、收支核对单 ----------
CREATE TABLE IF NOT EXISTS pj_ledger_check (
    id                    BIGINT        PRIMARY KEY,
    check_no              VARCHAR(40)   NOT NULL,
    period                VARCHAR(7)    NOT NULL,
    status                VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    corp_income           NUMERIC(18,2) DEFAULT 0,
    corp_expense          NUMERIC(18,2) DEFAULT 0,
    corp_matched_count    INT           DEFAULT 0,
    corp_unmatched_count  INT           DEFAULT 0,
    corp_unmatched_amount NUMERIC(18,2) DEFAULT 0,
    ccb_income            NUMERIC(18,2) DEFAULT 0,
    ccb_expense           NUMERIC(18,2) DEFAULT 0,
    ccb_matched_count     INT           DEFAULT 0,
    ccb_unmatched_count   INT           DEFAULT 0,
    ccb_unmatched_amount  NUMERIC(18,2) DEFAULT 0,
    ccb_fee_amount        NUMERIC(18,2) DEFAULT 0,
    reimburse_count       INT           DEFAULT 0,
    reimburse_amount      NUMERIC(18,2) DEFAULT 0,
    referral_count        INT           DEFAULT 0,
    referral_amount       NUMERIC(18,2) DEFAULT 0,
    missing_bank_count    INT           DEFAULT 0,
    submitter_id          BIGINT,
    submit_time           TIMESTAMP,
    auditor_id            BIGINT,
    audit_time            TIMESTAMP,
    audit_remark          VARCHAR(500),
    remark                VARCHAR(500),
    create_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_ledger_check_no ON pj_ledger_check(check_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_ledger_check_period ON pj_ledger_check(period);
CREATE INDEX IF NOT EXISTS idx_ledger_check_status ON pj_ledger_check(status, period);

COMMENT ON TABLE pj_ledger_check IS '收支核对单（出纳按月核对银行流水与业务单据，总监批量审核）';
COMMENT ON COLUMN pj_ledger_check.status IS 'DRAFT=核对中 / SUBMITTED=待总监审核 / APPROVED=已审核 / REJECTED=已驳回';
COMMENT ON COLUMN pj_ledger_check.ccb_fee_amount IS '建行手续费合计（BR-004 并入对应转账成本）';
COMMENT ON COLUMN pj_ledger_check.missing_bank_count IS '已转账但未匹配到银行流水的业务单据数';

-- ---------- 二、菜单与权限 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002560, '收支信息管理', 1761400000000002400, 8, 'check', 'ledger/check/index', NULL,
       'N', 'Y', 'C', '0', '0', 'ledger:check:list', 'money', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '收支自动复核、出纳核对提交、总监批量审核'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002560);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT v.*
FROM (VALUES
    (1761400000000002561, '生成/提交核对单', 1761400000000002560, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:check:submit', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002562, '自动复核匹配', 1761400000000002560, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:check:match', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, ''),
    (1761400000000002563, '总监批量审核', 1761400000000002560, 3, '', NULL, NULL, 'N', 'Y', 'F', '0', '0', 'ledger:check:audit', '#', '', '', 1761000000000000100, '1761100000000000001'::BIGINT, NOW(), NULL::BIGINT, NULL::TIMESTAMP, '')
) AS v(menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
       is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
       create_by, create_time, update_by, update_time, remark)
WHERE NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.menu_id = v.menu_id);

-- 角色授权：超管 / 总监 / 财务（出纳）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM (VALUES
    (1761300000000000001::BIGINT), (1761300000000000010::BIGINT), (1761300000000000012::BIGINT)
) AS r(role_id)
CROSS JOIN (VALUES
    (1761400000000002560::BIGINT), (1761400000000002561::BIGINT),
    (1761400000000002562::BIGINT), (1761400000000002563::BIGINT)
) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
);

COMMIT;
