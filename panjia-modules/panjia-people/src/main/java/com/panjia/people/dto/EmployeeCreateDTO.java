package com.panjia.people.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 新增员工请求。
 * <p>
 * 基本信息 + 算薪配置一个弹窗提交；工号 = 系统账号；
 * 岗位为岗位名集合（多岗位 1:1 展开角色）。
 */
@Data
public class EmployeeCreateDTO {

    /** 工号（必填，唯一，= 系统登录账号） */
    @NotBlank(message = "工号不能为空")
    private String employeeCode;

    /** 姓名（必填） */
    @NotBlank(message = "姓名不能为空")
    private String employeeName;

    /** 归属部门 ID（必填，部门树选择） */
    @NotNull(message = "门店/组别不能为空")
    private Long deptId;

    /** 岗位名集合（必填，多选，如 ["经纪人","培训师"]） */
    @NotEmpty(message = "职位不能为空")
    private List<String> postNames;

    /** 职级编码（A0~A5/S1/S2） */
    @NotBlank(message = "职级不能为空")
    private String levelCode;

    /** 电话 */
    private String phone;

    /** 身份证号（平台加密器启用后 AES 存储） */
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

    /** 入职时间（必填，fact 生效日） */
    @NotNull(message = "入职时间不能为空")
    private LocalDate hireDate;

    /** 状态（ACTIVE/PARTTIME/LEFT/PENDING，默认 ACTIVE） */
    private String status;

    /** 离职时间（status=LEFT 时填写） */
    private LocalDate leaveDate;

    /** 是否缴社保（兼容旧调用；socialStatus 优先） */
    private Boolean socialInsured;

    /** 社保状态（COMPANY=本公司缴纳 / EXTERNAL=他处已缴 / NONE=未缴纳） */
    private String socialStatus;

    /** 社保金额（自定义；null=用全局默认算法，仅 socialInsured=true 时生效） */
    private BigDecimal socialFee;

    /** 是否缴公积金 */
    private Boolean housingInsured;

    /** 公积金金额（自定义；null=用全局默认，仅 housingInsured=true 时生效） */
    private BigDecimal housingFund;

    /** 是否买商业保险 */
    private Boolean commercialInsured;

    /** 商业保险金额（自定义；null=用全局默认 21 元，仅 commercialInsured=true 时生效） */
    private BigDecimal commercialFee;

    /** 是否住宿舍 */
    private Boolean dormitory;

    /** 宿舍费金额（自定义；null=用全局默认，仅 dormitory=true 时生效） */
    private BigDecimal dormitoryFee;

    /** 是否兼职 */
    private Boolean parttime;

    /** 新签业绩不计入所属组别店长的团队业绩（null=false） */
    private Boolean excludeTeam;

    /** 伯乐工号（服务端按工号解析为伯乐员工 ID） */
    private String mentorCode;

    /**
     * 伯乐员工 ID（导入侧预解析后直传，绕过 resolveMentorIdByCode 的库内查询）。
     * <p>
     * 用于员工导入场景：阶段 B 落地循环里伯乐可能尚未入库（伯乐行排在千里马后），
     * 此时由导入侧维护「本批次已创建工号 → 员工 ID」缓存预解析后直传，
     * 避免 createEmployee 内部再次查库抛「伯乐工号不存在」。
     * <br>非 null 时优先于 mentorCode；null 时回退到 mentorCode 走库内解析（员工管理界面路径）。
     */
    private Long mentorId;

    /** 备注 */
    private String remark;
}
