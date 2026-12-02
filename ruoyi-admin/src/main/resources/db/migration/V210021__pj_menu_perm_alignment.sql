-- ============================================================
-- V210021 菜单权限码对齐（A 类修复）
-- 依据：perm_audit.py 三源交叉比对（生产库 sys_menu / 后端 @SaCheckPermission / 前端 v-hasPermi）。
-- 内容：
--   1) 删除 4 个死按钮：前后端均无任何引用（前端实际走 workflow:task:edit / perf:adjust:add）。
--   2) 4 个导入页面的 perms 对齐为后端实际校验码 import:batch:list，
--      消除「开了导入页面却拿不到接口权限、需靠同时挂批次查询兜底」的脆弱设计。
-- 注意：不动已执行迁移（V210019/V210020 已在生产库执行），增量一律走新版本。
-- ============================================================

-- ---------- 1) 删除 4 个死按钮 ----------
-- 先清理角色-菜单关联，再删菜单节点（已确认这 4 个均为叶子按钮，无下级节点）
DELETE FROM sys_role_menu
WHERE menu_id IN (
    1761400000000002611, -- 新签明细 / 业绩查询     perf:fact:query
    1761400000000002623, -- 新签调整 / 调整单审批   perf:adjust:approve
    1761400000000002624, -- 新签调整 / 执行调整     perf:adjust:execute
    1761400000000002625  -- 新签调整 / 取消调整     perf:adjust:edit
);

DELETE FROM sys_menu
WHERE menu_id IN (
    1761400000000002611,
    1761400000000002623,
    1761400000000002624,
    1761400000000002625
);

-- ---------- 2) 4 个导入页面 perms 对齐 import:batch:list ----------
-- 仅当当前仍为旧值时更新，避免误覆盖人工调整
UPDATE sys_menu
SET perms = 'import:batch:list', update_time = now()
WHERE menu_id IN (
    1761400000000002101, -- 贝壳新签导入 import:shell:list
    1761400000000002102, -- 考勤数据导入 import:attendance:list
    1761400000000002103, -- 积分数据导入 import:score:list
    1761400000000002105  -- 贝壳实收导入 import:shell:list
)
  AND perms IN ('import:shell:list', 'import:attendance:list', 'import:score:list');

-- ---------- 校验 ----------
DO $$
DECLARE
    v_dead     INT;
    v_import   INT;
BEGIN
    -- 4 个死按钮应已不存在
    SELECT count(*) INTO v_dead
    FROM sys_menu
    WHERE menu_id IN (1761400000000002611, 1761400000000002623, 1761400000000002624, 1761400000000002625);
    IF v_dead <> 0 THEN
        RAISE EXCEPTION 'V210021 死按钮删除失败，仍剩 % 条', v_dead;
    END IF;

    -- 4 个导入页面应已对齐为 import:batch:list
    SELECT count(*) INTO v_import
    FROM sys_menu
    WHERE menu_id IN (1761400000000002101, 1761400000000002102, 1761400000000002103, 1761400000000002105)
      AND perms = 'import:batch:list';
    IF v_import <> 4 THEN
        RAISE EXCEPTION 'V210021 导入页面改码失败，期望 4 条对齐，实际 % 条', v_import;
    END IF;
END $$;
