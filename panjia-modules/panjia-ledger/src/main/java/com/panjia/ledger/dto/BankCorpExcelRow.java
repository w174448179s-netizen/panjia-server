package com.panjia.ledger.dto;

import org.apache.fesod.sheet.annotation.ExcelProperty;
import lombok.Data;

/**
 * 对公账户流水 Excel 行。
 * <p>模板列：交易时间 / 主机交易流水号 / 借方发生额 / 贷方发生额 / 账户余额 / 凭证号 / 摘要 / 对方账号 / 对方账号名称 / 对方开户行。</p>
 */
@Data
public class BankCorpExcelRow {

    @ExcelProperty("交易时间")
    private String transactionTime;

    @ExcelProperty("主机交易流水号")
    private String statementNo;

    /** 借方发生额（支出） */
    @ExcelProperty("借方发生额")
    private String expenseAmount;

    /** 贷方发生额（收入） */
    @ExcelProperty("贷方发生额")
    private String incomeAmount;

    @ExcelProperty("账户余额")
    private String balanceAmount;

    @ExcelProperty("凭证号")
    private String voucherNo;

    @ExcelProperty("摘要")
    private String summary;

    @ExcelProperty("对方账号")
    private String counterpartyAccount;

    @ExcelProperty("对方账号名称")
    private String counterpartyName;

    @ExcelProperty("对方开户行")
    private String counterpartyBank;
}
