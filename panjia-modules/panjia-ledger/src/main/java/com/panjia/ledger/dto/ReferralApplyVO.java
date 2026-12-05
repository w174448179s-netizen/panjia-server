package com.panjia.ledger.dto;

import com.panjia.ledger.domain.ReferralApply;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 老客户推荐奖展示（列表 / 详情 / 审批详情通用）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ReferralApplyVO extends ReferralApply {

    private String deptName;

    private String applicantName;

    private String newSignDeptName;

    /** 合同是否已存在新签业绩 */
    private Boolean contractMatched;

    /** 新签业绩金额（系统已有业绩时回填） */
    private BigDecimal contractAmount;

    /** 新签业绩归属门店名称（系统已有业绩时回填） */
    private String contractDeptName;

    /** 新签签约日期（系统已有业绩时回填） */
    private LocalDate contractSignDate;

    /** 已关联银行流水（单据 → 流水追溯） */
    private List<MatchedBankRefVO> matchedBanks = new ArrayList<>();
}
