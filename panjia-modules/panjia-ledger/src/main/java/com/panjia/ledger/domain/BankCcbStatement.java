package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 建行私卡流水。
 * <p>无交易流水号，导入时生成「建行记账流水号」（JH-yyyyMMdd-seq）；只能人工匹配（F-003）。</p>
 */
@Data
@TableName("pj_bank_ccb_statement")
public class BankCcbStatement implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String MATCH_UNMATCHED = "UNMATCHED";
    public static final String MATCH_MATCHED = "MATCHED";
    public static final String MATCH_IGNORED = "IGNORED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 建行记账流水号（系统生成，唯一） */
    private String serialNo;

    /** 去重键（记账日|交易时间|支出|收入|对方账号|摘要） */
    private String dedupKey;

    private LocalDate bookDate;

    private LocalDateTime transactionTime;

    private String period;

    private BigDecimal expenseAmount;

    private BigDecimal incomeAmount;

    private BigDecimal balanceAmount;

    private String currency;

    private String summary;

    private String counterpartyAccount;

    private String counterpartyName;

    private String location;

    /** 是否收费/手续费行 */
    private Boolean feeFlag;

    /** 手续费关联的目标转账流水号 */
    private String feeOfSerialNo;

    private String matchStatus;

    private String matchBizType;

    private Long matchBizId;

    private LocalDateTime matchTime;

    private Long batchId;

    private Integer rawRowNo;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /** 匹配业务名称（回填展示，不落库） */
    @TableField(exist = false)
    private String matchBizName;
}
