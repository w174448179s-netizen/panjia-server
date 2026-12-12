package com.panjia.ledger.dto;

import org.apache.fesod.sheet.annotation.ExcelProperty;
import lombok.Data;

/**
 * 建行私卡流水 Excel 行。
 */
@Data
public class BankCcbExcelRow {

    @ExcelProperty("记账日")
    private String bookDate;

    @ExcelProperty("交易日期")
    private String transactionDate;

    @ExcelProperty("交易时间")
    private String transactionTime;

    @ExcelProperty("支出")
    private String expenseAmount;

    @ExcelProperty("收入")
    private String incomeAmount;

    @ExcelProperty("账户余额")
    private String balanceAmount;

    @ExcelProperty("币种")
    private String currency;

    @ExcelProperty("摘要")
    private String summary;

    @ExcelProperty("对方账号")
    private String counterpartyAccount;

    @ExcelProperty("对方户名")
    private String counterpartyName;

    @ExcelProperty("交易地点")
    private String location;
}
