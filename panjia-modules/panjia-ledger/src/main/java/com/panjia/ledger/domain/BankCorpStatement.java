package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 对公账户流水（民生银行）。
 * <p>同一主机交易流水号可能对应多行（主交易 + 手续费等）；导入后按流水号自动匹配已转账报销单（F-003）。</p>
 */
@Data
@TableName("pj_bank_corp_statement")
public class BankCorpStatement implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 匹配状态：未匹配 */
    public static final String MATCH_UNMATCHED = "UNMATCHED";
    /** 匹配状态：已匹配 */
    public static final String MATCH_MATCHED = "MATCHED";
    /** 匹配状态：已忽略 */
    public static final String MATCH_IGNORED = "IGNORED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 主机交易流水号（同一流水号可对应主交易与手续费多行，非唯一） */
    private String statementNo;

    private Long storeDeptId;

    private String storeName;

    private LocalDateTime transactionTime;

    private String period;

    private String category;

    /** 凭证号 */
    private String voucherNo;

    private String summary;

    /** 对方账号 */
    private String counterpartyAccount;

    /** 对方账号名称 */
    private String counterpartyName;

    /** 对方开户行 */
    private String counterpartyBank;

    private BigDecimal incomeAmount;

    private BigDecimal expenseAmount;

    private BigDecimal balanceAmount;

    private String remark;

    /** UNMATCHED / MATCHED / IGNORED */
    private String matchStatus;

    /** REIMBURSE / REFERRAL / SALARY / SOCIAL / TAX / OTHER */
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
