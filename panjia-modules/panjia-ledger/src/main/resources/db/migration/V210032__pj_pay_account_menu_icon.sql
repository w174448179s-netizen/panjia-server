-- ============================================================================
-- 修正「付款账户配置」菜单图标。
-- 说明：目录/菜单（menu_type=C/M）的 icon 必须是前端 src/assets/icons/svg 下的图标名，
--       '#' 只适用于按钮（menu_type=F），否则左侧菜单不显示图标。
-- ============================================================================

BEGIN;

UPDATE sys_menu
SET icon = 'money',
    update_time = NOW()
WHERE menu_id = 1761400000000002564
  AND (icon IS NULL OR icon = '' OR icon = '#');

COMMIT;
