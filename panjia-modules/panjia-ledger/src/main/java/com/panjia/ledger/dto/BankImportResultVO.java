package com.panjia.ledger.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 银行流水导入结果。
 */
@Data
public class BankImportResultVO {

    private Long batchId;

    /** 文件解析到的数据行数 */
    private int total;

    /** 新增行数 */
    private int inserted;

    /** 更新（重复流水覆盖）行数 */
    private int updated;

    /** 跳过（同批次重复 / 库中已存在）行数 */
    private int skipped;

    /** 跳过明细（第 N 行：原因） */
    private List<String> skippedDetails = new ArrayList<>();

    /** 失败行数 */
    private int failCount;

    /** 逐行错误（第 N 行：原因） */
    private List<String> errors = new ArrayList<>();
}
