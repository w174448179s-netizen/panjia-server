package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.BankImportBatch;
import org.apache.ibatis.annotations.Mapper;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

/**
 * 银行流水导入批次 Mapper。
 */
@Mapper
public interface BankImportBatchMapper extends BaseMapperPlus<BankImportBatch, BankImportBatch> {
}
