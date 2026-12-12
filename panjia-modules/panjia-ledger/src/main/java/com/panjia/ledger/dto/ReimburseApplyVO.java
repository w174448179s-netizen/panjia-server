package com.panjia.ledger.dto;

import com.panjia.ledger.domain.ReimburseApply;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.ArrayList;
import java.util.List;

/**
 * 报销单展示（列表 / 详情 / 审批详情通用）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ReimburseApplyVO extends ReimburseApply {

    private String deptName;

    private String applicantName;

    /** 科目摘要，如「办公费 100.00；差旅费 200.00」 */
    private String itemSummary;

    private List<ReimburseItemVO> items = new ArrayList<>();

    /** 已关联银行流水（单据 → 流水追溯） */
    private List<MatchedBankRefVO> matchedBanks = new ArrayList<>();
}
