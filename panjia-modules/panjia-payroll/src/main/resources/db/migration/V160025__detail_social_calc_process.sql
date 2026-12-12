-- ===================================================================
-- V160025: 社保扣款计算过程透明化
-- pj_payroll_detail 新增 social_calc_process：社保扣款的基数/比例/来源
-- JSON {"mode":"RATIO|CUSTOM|LEVEL_FIXED|EXEMPT","level":"A3","base":1681.30,"ratio":0.70,"fee":1176.91,"employer":504.39}
-- base = 门店社保基数（DEPT 政策，未配置回退全局）；ratio 仅 RATIO 模式落库
-- CUSTOM = 员工档案核定金额（SOCIAL_FEE），LEVEL_FIXED = 职级固定额，EXEMPT = 兼职/未参保/他处已缴
-- ===================================================================

ALTER TABLE pj_payroll_detail
    ADD COLUMN IF NOT EXISTS social_calc_process text;

COMMENT ON COLUMN pj_payroll_detail.social_calc_process IS '社保扣款计算过程 JSON（mode/level/base/ratio/fee/employer）；历史批次为空';
