package com.panjia.people.domain;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 算薪事实类型枚举（V5.2 冻结 8 类）。
 * <p>
 * 绑定到人身上的只有开关/标签/关系：职级、状态、社保、公积金、商业保险、
 * 宿舍、兼职、伯乐。社保基数/比例、公积金金额等客户级规则归 payroll 域规则 JSON。
 * <p>
 * 存储约定：DB 字段 fact_type VARCHAR(16) 存 code（code 固定取枚举名）。
 */
public enum FactType {

    /** 职级编码（A0~A5/S1/S2） */
    LEVEL("职级"),

    /** 员工状态（ACTIVE/PARTTIME/LEFT/PENDING） */
    STATUS("状态"),

    /** 归属部门 ID（值为 dept_id；按归属月记录调店时间轴，收支报表按月份取当时部门） */
    DEPT("归属部门"),

    /** 是否缴社保（由 SOCIAL_STATUS 派生，保留给算薪引擎使用） */
    SOCIAL("社保"),

    /** 社保状态（COMPANY=本公司缴纳 / EXTERNAL=他处已缴 / NONE=未缴纳） */
    SOCIAL_STATUS("社保状态"),

    /** 社保金额（自定义；null=用全局默认算法，仅 SOCIAL=true 时生效） */
    SOCIAL_FEE("社保金额"),

    /** 是否缴公积金 */
    HOUSING("公积金"),

    /** 公积金金额（自定义；null=用全局默认，仅 HOUSING=true 时生效） */
    HOUSING_FUND("公积金金额"),

    /** 是否买商业保险 */
    COMMERCIAL("商业保险"),

    /** 商业保险金额（自定义；null=用全局默认 21 元，仅 COMMERCIAL=true 时生效） */
    COMMERCIAL_FEE("商业保险金额"),

    /** 是否住宿舍 */
    DORMITORY("宿舍"),

    /** 宿舍费金额（自定义；null=用全局默认，仅 DORMITORY=true 时生效） */
    DORMITORY_FEE("宿舍费金额"),

    /** 是否兼职 */
    PARTTIME("兼职"),

    /** 伯乐员工 ID */
    MENTOR("伯乐"),

    /** 新签业绩不计入所属组别店长的团队业绩（true=排除；只影响店长团队提成与其社保人数，不影响总监跳点/本人提成/伯乐奖励） */
    EXCLUDE_TEAM("不计入店长团队"),

    /** 绩效方案编码（值为 pj_payroll_perf_scheme.code；空=未指派，算薪按默认方案积分绩效） */
    PERF_SCHEME("绩效方案");

    /** 事实类型码（DB / JSON 存储值，与枚举名一致） */
    private final String code;

    /** 事实类型中文名（变更日志展示） */
    private final String desc;

    FactType(String desc) {
        this.code = name();
        this.desc = desc;
    }

    /**
     * 获取事实类型码。
     *
     * @return 类型码
     */
    @JsonValue
    public String getCode() {
        return code;
    }

    /**
     * 获取事实类型中文名。
     *
     * @return 中文名
     */
    public String getDesc() {
        return desc;
    }

    /**
     * 按 code 解析事实类型。
     *
     * @param code 类型码
     * @return 事实类型；无法识别时返回 null
     */
    public static FactType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        for (FactType type : values()) {
            if (type.code.equals(code)) {
                return type;
            }
        }
        return null;
    }
}
