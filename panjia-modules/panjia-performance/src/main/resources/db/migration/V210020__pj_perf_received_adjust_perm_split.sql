-- 实收调整权限码与新签调整分离（perf:received:adjust:* 独立于 perf:adjust:*）
-- V210019 创建按钮节点时实收调整暂复用 perf:adjust:add；本迁移将其切换为独立权限码。
-- 注意：V210019 已在测试/生产库执行，严禁再修改其内容（会导致 Flyway 校验和失败），增量一律走新版本。
UPDATE sys_menu SET perms = 'perf:received:adjust:add',   update_time = now() WHERE menu_id = 1761400000000002682;
UPDATE sys_menu SET perms = 'perf:received:adjust:list',  update_time = now() WHERE menu_id = 1761400000000002634;
UPDATE sys_menu SET perms = 'perf:received:adjust:query', update_time = now() WHERE menu_id = 1761400000000002635;
