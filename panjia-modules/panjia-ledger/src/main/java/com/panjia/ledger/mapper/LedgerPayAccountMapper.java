package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.LedgerPayAccount;
import org.apache.ibatis.annotations.Mapper;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

/**
 * 付款账户配置 Mapper。
 */
@Mapper
public interface LedgerPayAccountMapper extends BaseMapperPlus<LedgerPayAccount, LedgerPayAccount> {
}
