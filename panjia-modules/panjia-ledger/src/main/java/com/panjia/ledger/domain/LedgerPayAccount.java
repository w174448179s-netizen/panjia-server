package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 付款账户配置（门店公户 + 建行私卡）。
 * <p>总监审核报销时按申请门店带出对应公户，也可改选其他账户。</p>
 */
@Data
@TableName("pj_ledger_pay_account")
public class LedgerPayAccount implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String TYPE_CORP = "CORP";
    public static final String TYPE_CCB = "CCB";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 归属门店部门 ID；建行私卡为空（全部门店可选） */
    private Long deptId;

    /** CORP=对公账户 / CCB=建行私卡 */
    private String accountType;

    private String accountName;

    private Integer sortOrder;

    /** 0=启用 / 1=停用 */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
