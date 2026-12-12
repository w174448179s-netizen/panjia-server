-- ============================================================================
-- 报销付款账户：总监审核环节指定具体付款账户
-- 门店公户映射：龙湖店→花照天街公户 / 花照云庭店→人居天街公户 / 长庆店→一亩田园公户 /
--               锦城名都店→有德有舍公户 / 西派少城店→有舍有德公户；另含建设银行私卡
-- ID 段：付款账户 1761400000000002580~2585；按钮权限 1761400000000002557
-- ============================================================================

BEGIN;

-- ---------- 一、报销单增加具体付款账户名称 ----------
ALTER TABLE pj_reimburse_apply ADD COLUMN IF NOT EXISTS payment_account_name VARCHAR(100);
COMMENT ON COLUMN pj_reimburse_apply.payment_account_name IS '总监审核指定的具体付款账户（花照天街公户/人居天街公户/……/建设银行私卡）';

-- ---------- 二、付款账户配置 ----------
CREATE TABLE IF NOT EXISTS pj_ledger_pay_account (
    id           BIGINT       PRIMARY KEY,
    dept_id      BIGINT,
    account_type VARCHAR(10)  NOT NULL,
    account_name VARCHAR(100) NOT NULL,
    sort_order   INT          DEFAULT 0,
    status       VARCHAR(1)   DEFAULT '0',
    create_time  TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_time  TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_pay_account_name ON pj_ledger_pay_account(account_name);
CREATE UNIQUE INDEX IF NOT EXISTS uk_pay_account_dept ON pj_ledger_pay_account(dept_id)
    WHERE dept_id IS NOT NULL;

COMMENT ON TABLE pj_ledger_pay_account IS '付款账户配置（门店公户 + 建行私卡），总监审核时选择';
COMMENT ON COLUMN pj_ledger_pay_account.dept_id IS '归属门店部门ID；建行私卡为空（全部门店可选）';
COMMENT ON COLUMN pj_ledger_pay_account.account_type IS 'CORP=对公账户 / CCB=建行私卡';

-- 5 家门店公户（按门店名称关联，避免依赖环境内的固定部门 ID）
INSERT INTO pj_ledger_pay_account (id, dept_id, account_type, account_name, sort_order)
SELECT v.id, d.dept_id, 'CORP', v.account_name, v.sort_order
FROM (VALUES
    (1761400000000002581::BIGINT, '龙湖店',     '花照天街公户', 1),
    (1761400000000002582::BIGINT, '花照云庭店', '人居天街公户', 2),
    (1761400000000002583::BIGINT, '长庆店',     '一亩田园公户', 3),
    (1761400000000002584::BIGINT, '锦城名都店', '有德有舍公户', 4),
    (1761400000000002585::BIGINT, '西派少城店', '有舍有德公户', 5)
) AS v(id, dept_name, account_name, sort_order)
JOIN sys_dept d ON d.dept_name = v.dept_name AND d.del_flag = '0'
WHERE NOT EXISTS (SELECT 1 FROM pj_ledger_pay_account t WHERE t.account_name = v.account_name);

-- 建行私卡（不绑定门店）
INSERT INTO pj_ledger_pay_account (id, dept_id, account_type, account_name, sort_order)
SELECT 1761400000000002580, NULL, 'CCB', '建设银行私卡', 99
WHERE NOT EXISTS (SELECT 1 FROM pj_ledger_pay_account WHERE account_name = '建设银行私卡');

-- ---------- 三、菜单权限：总监审核 ----------
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002557, '总监审核', 1761400000000002540, 4, '', NULL, NULL, 'N', 'Y', 'F', '0', '0',
       'ledger:reimburse:audit', '#', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '总监审核报销并指定付款账户'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002557);

-- 角色授权：超管 / 总监
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, 1761400000000002557
FROM (VALUES (1761300000000000001::BIGINT), (1761300000000000010::BIGINT)) AS r(role_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = 1761400000000002557
);

COMMIT;
