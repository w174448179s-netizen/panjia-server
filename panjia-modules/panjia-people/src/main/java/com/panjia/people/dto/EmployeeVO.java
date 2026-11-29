package com.panjia.people.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 员工列表行 / 详情视图。
 * <p>
 * 列表与详情共用：岗位名集合由 sys_user_post 实时聚合，
 * 算薪字段来自 salary_record 当前态。
 */
@Data
public class EmployeeVO {

    /** 员工 ID */
    private Long employeeId;

    /** 工号 */
    private String employeeCode;

    /** 姓名 */
    private String employeeName;

    /** 归属部门 ID */
    private Long deptId;

    /** 部门全路径名（门店/组别） */
    private String deptName;

    /** 岗位名集合（sys_user_post 实时聚合，多岗位 / 分隔展示） */
    private List<String> postNames;

    /** 状态（ACTIVE/PARTTIME/LEFT/PENDING） */
    private String status;

    /** 职级编码 */
    private String levelCode;

    /** 是否缴社保（他处已缴时为 true，不扣未参保提点） */
    private Boolean socialInsured;

    /** 社保状态（COMPANY=本公司缴纳 / EXTERNAL=他处已缴 / NONE=未缴纳） */
    private String socialStatus;

    /** 社保金额（自定义；null=用全局默认算法） */
    private BigDecimal socialFee;

    /** 是否缴公积金 */
    private Boolean housingInsured;

    /** 公积金金额（自定义；null=用全局默认） */
    private BigDecimal housingFund;

    /** 是否买商业保险 */
    private Boolean commercialInsured;

    /** 商业保险金额（自定义；null=用全局默认 21 元） */
    private BigDecimal commercialFee;

    /** 是否住宿舍 */
    private Boolean dormitory;

    /** 宿舍费金额（自定义；null=用全局默认） */
    private BigDecimal dormitoryFee;

    /** 是否兼职 */
    private Boolean isPartTime;

    /** 新签业绩不计入所属组别店长的团队业绩 */
    private Boolean excludeTeam;

    /** 绩效方案编码（空/null=未指派，算薪按默认方案积分绩效） */
    private String perfSchemeCode;

    /** 伯乐员工 ID */
    private Long mentorEmployeeId;

    /** 伯乐姓名 */
    private String mentorName;

    /** 伯乐工号 */
    private String mentorCode;

    /** 电话 */
    private String phone;

    /** 身份证号（详情展示，列表不返回） */
    private String idCard;

    /** 户口所在地 */
    private String residence;

    /** 现住地址 */
    private String currentAddress;

    /** 性别（字典 panjia_employee_gender：MALE/FEMALE） */
    private String gender;

    /** 工资卡开户银行 */
    private String bankName;

    /** 工资卡开户支行 */
    private String bankBranch;

    /** 工资卡卡号（本人） */
    private String bankCardNo;

    /** 报道时间 */
    private LocalDate reportDate;

    /** 入职时间 */
    private LocalDate hireDate;

    /** 离职时间 */
    private LocalDate leaveDate;

    /** 关联系统账户 ID */
    private Long userId;

    /** 备注 */
    private String remark;
}
