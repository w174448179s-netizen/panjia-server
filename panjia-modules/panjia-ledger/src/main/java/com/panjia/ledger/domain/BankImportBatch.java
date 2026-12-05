package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 银行流水导入批次（对公 / 建行共用）。
 */
@Data
@TableName("pj_bank_import_batch")
public class BankImportBatch implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** CORP=对公账户 / CCB=建行私卡 */
    private String bankType;

    private String fileName;

    private Integer totalRows;

    private Integer successRows;

    private Integer failRows;

    private String status;

    private String errorMsg;

    private Long operatorId;

    private LocalDateTime createTime;

    private LocalDateTime finishTime;
}
