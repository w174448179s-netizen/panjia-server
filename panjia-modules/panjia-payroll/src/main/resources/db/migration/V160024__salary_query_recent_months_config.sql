-- ============================================================
-- V160024
-- 员工工资查询：可见月数 → 参数管理（sys_config）
--
-- 背景：员工端「综合查询 → 工资查询」默认可见本人全部历史工资；
--       现需由运维在参数管理配置一个数字 N，限制员工只能查看最近 N 个月的工资。
--       例：N=1 → 仅能查最近一个月的工资；N=3 → 最近三个月。
-- 口径：取本人实际有工资明细且对员工可见的批次，按归属月（YYYY-MM）倒序，
--       保留最近 N 个不同归属月；N<=0 或未配置时不限制（保持原行为）。
--       以「本人最新可见批次」为锚点而非当前自然月，避免当月工资尚未发放时
--       近 1 月查不到数据的体验问题。
-- 生效：走 RuoYi 参数缓存，参数改动即时生效，无需重启。
-- 代码兜底：参数为空或解析失败时视为不限制（见 PayrollBatchService）。
-- 幂等：按 config_key 判重，重复执行不报错。
-- ============================================================

INSERT INTO sys_config (config_id, config_name, config_key, config_value, config_type,
                        create_dept, create_by, create_time, remark)
SELECT 1761500000000000100,
       '薪酬-员工工资查询可见月数',
       'panjia.payroll.salary.query.recent-months',
       '0',
       'Y',
       1761000000000000100,
       1761100000000000001,
       now(),
       '员工端工资查询可见的最近月数：正整数 N=仅最近 N 个月工资；0/负数/留空=不限制。以本人最新可见批次为锚点，按归属月倒序取最近 N 个不同月'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_config WHERE config_key = 'panjia.payroll.salary.query.recent-months'
);
