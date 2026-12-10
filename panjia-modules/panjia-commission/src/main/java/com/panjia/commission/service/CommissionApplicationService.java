package com.panjia.commission.service;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.context.mock.SaRequestForMock;
import cn.dev33.satoken.context.mock.SaResponseForMock;
import cn.dev33.satoken.context.mock.SaStorageForMock;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.util.DeptScopeUtils;
import com.panjia.commission.domain.ApplicationStatus;
import com.panjia.commission.domain.CommissionApplication;
import com.panjia.commission.domain.CommissionConsumeLog;
import com.panjia.commission.domain.CommissionItem;
import com.panjia.commission.domain.ItemStatus;
import com.panjia.commission.domain.ReversedReason;
import com.panjia.commission.domain.bo.CommissionApplyBo;
import com.panjia.commission.domain.vo.CommissionBatchResultVo;
import com.panjia.commission.domain.vo.CommissionContractVo;
import com.panjia.commission.mapper.CommissionApplicationMapper;
import com.panjia.commission.mapper.CommissionConsumeLogMapper;
import com.panjia.commission.mapper.CommissionItemMapper;
import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.dto.PerformanceContractSummaryDTO;
import com.panjia.contracts.dto.PerformanceFactSummaryDTO;
import com.panjia.contracts.event.CommissionApprovedEvent;
import com.panjia.contracts.event.EventPort;
import com.panjia.contracts.port.ApprovalAction;
import com.panjia.contracts.port.ApprovalPort;
import com.panjia.contracts.port.ApprovalStartCmd;
import com.panjia.contracts.port.CommissionPerformanceQueryPort;
import com.panjia.contracts.port.ConversionFactorPort;
import com.panjia.contracts.port.MyTaskBrief;
import com.panjia.contracts.port.PeriodCloseQueryPort;
import com.panjia.contracts.port.ReceivedApplyPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.ServletUtils;
import org.dromara.common.core.utils.SpringUtils;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.ConfigService;
import org.dromara.system.api.DeptService;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 结佣申请服务（按合同发起 / 提交 / 审批锁定，结佣域详细设计 §4.1~§4.2，新流程 §3）。
 * <p>
 * 申请单粒度 = <b>合同 + 业绩归属月</b>：一个合同当月一张申请单，独立提交、独立审批。
 * <p>
 * 新业务口径：
 * <ul>
 *   <li>仅可对<b>实收审批通过</b>（received_apply APPROVED）的实收业绩发起（§3.2）；</li>
 *   <li>金额为结佣业绩金额（PERF_REAL 原样透传），0 值实收不入单（ADR B14）；</li>
 *   <li>审批流 commission_apply：申请人 → 总监 → 财务；总监发起时系统自动过总监节点（§3.1）；</li>
 *   <li>实收=应收无差异：互斥网关 skip_condition 跳过财务，总监通过后直接结束（§3.4 / T-04）；</li>
 *   <li>有差异：总监通过时系统自动把实收对齐应收（合同+每人明细都改），再流转财务人工审批（§3.5）；</li>
 *   <li>审批通过月 = 工资归属月 approved_month（V4.2 硬要求 1）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommissionApplicationService {

    private static final DateTimeFormatter PERIOD_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final DateTimeFormatter APPLY_NO_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    /** 结佣口径：实收业绩（结佣确认对象） */
    private static final String FACT_TYPE_REAL = "PERF_REAL";

    /** 业绩口径：应收业绩（参照口径，非审批对象） */
    private static final String FACT_TYPE_EXPECT = "PERF_EXPECT";

    /** 补收只读行状态（到账月无正向新签、且此前已发生退单后的正向到账）：不参与审批/结佣 */
    private static final String RECEIVED_ONLY_STATUS = "RECEIVED_ONLY";

    private static final String NODE_DIRECTOR = "capp_director";
    private static final String NODE_FINANCE = "capp_finance";
    /** 业务角色标识，与 flow_node.permission_flag 的 role:…010 对应（总监发起自动判定用）。 */
    private static final String ROLE_DIRECTOR = "director";

    /** 配置开关：实收应收无差异时跳过财务节点（默认开启）。 */
    private static final String CONFIG_SKIP_FINANCE_WHEN_MATCH = "panjia.commission.skip_finance_when_match";

    private final CommissionApplicationMapper applicationMapper;
    private final CommissionItemMapper itemMapper;
    private final CommissionConsumeLogMapper consumeLogMapper;
    /** 折算比例唯一来源：契约层端口（规则表由薪酬域持有，本域不直连） */
    private final ConversionFactorPort conversionFactorPort;
    private final CommissionPerformanceQueryPort performanceQueryPort;
    private final PeriodCloseQueryPort periodCloseQueryPort;
    private final EventPort eventPort;
    private final ApprovalPort approvalPort;
    private final ConfigService configService;
    private final DeptService deptService;
    /** 角色数据权限解析（完全按 sys_role.data_scope） */
    private final com.panjia.common.datascope.PanjiaDataScopeService dataScopeService;
    /** 员工档案查询（仅本人数据权限时按登录用户解析 employeeId） */
    private final com.panjia.contracts.port.EmployeeMainDataQueryPort employeeMainDataQueryPort;
    private final TaskExecutor taskExecutor;
    /** 实收域端口：实收自动审批通过触发结佣自动发起时，回填实收审批单留痕 */
    private final ReceivedApplyPort receivedApplyPort;

    /**
     * 批量发起上下文：承载在批量入口预加载的数据，贯穿 doBatchApply → apply →
     * createApplicationWithItems 调用链，避免逐合同重复查询（N 次全表/单行查询→1 次批量查询）。
     * <ul>
     *   <li>{@code factsMap}：同步阶段已查的实收事实，建单直接复用</li>
     *   <li>{@code expectedAmounts}：全期间合同汇总一次性加载，建单按 contractNo 取值</li>
     *   <li>{@code activeApps}：一条 IN 查询取所有合同当期活跃申请单</li>
     * </ul>
     * 单合同发起路径 ctx=null，走原有逐单查询逻辑。
     */
    private static class BatchApplyContext {
        /** 输入合同号/订单号 → 实收事实列表（同步阶段查到，异步复用） */
        final Map<String, List<PerformanceFactSummaryDTO>> factsMap = new HashMap<>();
        /** 合同号 → 应收金额（全期间一次加载） */
        final Map<String, BigDecimal> expectedAmounts = new HashMap<>();
        /** 输入字符串 → 活跃申请单（SUBMITTED/APPROVED/LOCKED） */
        final Map<String, CommissionApplication> activeApps = new HashMap<>();
        /**
         * 自动/人工发起时传入的待结佣新签事实；非空时建单只用这些事实，
         * 不再跨期全量加载（{@link #createSubmittedForFacts}）。
         */
        java.util.List<PerformanceFactSummaryDTO> groupFacts;
        /**
         * 实收审批通过事件触发的自动发起：跳过「该订单实收全部已审批」整单前置，
         * 改为「事件已代表所需实收单已审批」判定。
         */
        boolean skipReceivedApprovedCheck;
    }

    /**
     * 批量审批预检结果项：同步阶段已定位申请单 + 当前用户可办任务，
     * 异步办理直接用 taskId，无需重复查申请单/当前任务/节点。
     */
    private static class BatchApproveItem {
        /** 用户输入的合同号或订单号 */
        final String contractNo;
        final CommissionApplication application;
        final MyTaskBrief task;

        BatchApproveItem(String contractNo, CommissionApplication application, MyTaskBrief task) {
            this.contractNo = contractNo;
            this.application = application;
            this.task = task;
        }
    }

    // ==================== 发起结佣（按合同） ====================

    /**
     * 单个发起结佣并提交审批（拉取该订单事实 → 生成明细 → 立即提交进入审批流，§4.1/§3.1）。
     * <p>
     * 业务人员一次操作即完成发起+提交，无需再单独点"提交"按钮。
     * 驳回/作废单均为终态：明细已冲销、事实已释放，重新发起时直接新建一张单（2026-11-01 定稿）。
     * 新流程前置（§3.2）：订单实收事实必须已完成实收业绩审批（received APPROVED），否则拒绝。
     * <p>
     * 键口径（2026-10-12）：列表行合同号、订单号同传，<b>以订单号为准</b>——业务键 bizKey
     * 恒取订单号（同合同多订单各自独立发起、互不串单）；合同号用于 REAL 事实双键 AND 精确
     * 限定与申请单快照归一化。orderNo 为空（历史/手工入口）时 bizKey 退合同号，
     * 由 {@link #assertSingleOrderScope} 多订单防串单兜底拦截。
     * <p>
     * 与批量发起共用 {@link BatchApplyContext} 预加载机制：活跃单、实收事实、应收金额
     * 各一次查询载入上下文，消除 5 参 {@link #apply} 与 {@link #createApplicationWithItems}
     * 内部的逐项重复查询（P0：原单发链路 apply 与 createApplicationWithItems 各查一遍活跃单）。
     *
     * @param period     业绩归属月（结算月 YYYY-MM）
     * @param contractNo 合同号（必填）
     * @param orderNo    订单号（列表发起必传，为空退合同号口径）
     * @param operatorId 发起人 ID
     * @return 申请单（已提交，进入审批流）
     */
    @Transactional(rollbackFor = Exception.class)
    public CommissionApplication apply(String period, String contractNo, String orderNo, Long operatorId) {
        return doApplyFromBizKey(period, contractNo, orderNo, operatorId, false);
    }

    /**
     * 实收审批通过后自动发起并提交结佣（系统触发，2026-10-21 建，2026-10-29 扩大至人工审批）。
     * <p>
     * 由实收审批通过事件在「业务类型非二手买卖」时调用（系统自动通过、人工审批终审通过均触发，
     * 批次撤销重放除外）：结算月 = 实收月（事件 period），建单后直接提交审批；申请人节点以实收
     * 审批操作人身份办理，总监节点仍由人工审批（系统触发起人不享受总监自动过节点）。
     * <p>
     * 留痕：提交成功后把结佣申请单号回填实收审批单（同一事务），
     * 实收审批列表/详情据此提示「已自动发起结佣」。
     *
     * @param period          实收月 YYYY-MM（即结佣单期间）
     * @param contractNo      合同号（可空，空则退订单号）
     * @param orderNo         订单号（业务锚点）
     * @param receivedApplyId 实收审批单 ID（留痕回填）
     * @param operatorId      实收审批操作人 ID
     * @return 已提交的结佣申请单（一张实收单一结佣单；无可结佣内容时为空列表）
     */
    @Transactional(rollbackFor = Exception.class)
    public java.util.List<CommissionApplication> applyAutoOnReceivedApproved(String period, String contractNo,
                                                                            String orderNo, Long receivedApplyId,
                                                                            Long operatorId) {
        // 结佣口径（2026-10-30 定稿）：实收单驱动——一张实收审批单生成一张结佣单。
        // 期间 = 实收月；金额 = 该实收单对应的未结佣新签（归属月 ≤ 实收月，且与到账方向同号）。
        // 同号过滤保证「7 月签约、8 月退单」两笔新签各归各的单：8 月收到 7 月实收只结 7 月签约，
        // 9 月收到退款只结 8 月退单，不会把正负压成净额一张单。
        String receivedPeriod = resolveApplyPeriod(period);
        java.util.List<PerformanceFactSummaryDTO> facts =
            pickFactsForReceived(receivedPeriod, orderNo, contractNo);
        if (facts.isEmpty() || sumAmounts(facts).signum() == 0) {
            log.info("[结佣-实收驱动] 无待结佣新签，跳过：period={}, contractNo={}, orderNo={}",
                receivedPeriod, contractNo, orderNo);
            return java.util.List.of();
        }
        CommissionApplication application =
            createSubmittedForFacts(receivedPeriod, contractNo, orderNo, operatorId, facts, true, true);
        if (receivedApplyId != null) {
            receivedApplyPort.markAutoCommissionApply(receivedApplyId, application.getApplyNo());
        }
        return java.util.List.of(application);
    }

    /**
     * 自动发起的待结佣新签取数：未结佣新签事实（归属月 ≤ 实收月）中，**该实收月有同方向到账行**的部分。
     * <p>
     * 匹配只看「期间 + 金额方向」，<b>不按员工匹配</b>：
     * <ul>
     *   <li>期间：新签归属月 ≤ 实收月（未来期间的新签不提前结）；</li>
     *   <li>方向：正 = 签约到账结正常签约，负 = 退单退款结红冲，因此 8 月收到 7 月签约的实收
     *       不会把 8 月的退单红冲一并结掉；</li>
     *   <li>不按员工匹配：实收明细常按合同整包到账（一人一行）或退款只挂一人，
     *       而新签红冲是按角色人拆行的，按员工匹配会漏结其它人的红冲
     *       （如 8 月退款单 1 行、新签红冲 2 人 → 只结 1 人的负数）。</li>
     * </ul>
     * 同一张实收单里既有到账又有退款时，两个方向的新签各自命中，合并成同一张结佣单（净额）。
     * 该月查不到已审批实收行（方向无法判定）时才退回全部候选；只有反方向到账行时不结（钱还没到）。
     */
    private java.util.List<PerformanceFactSummaryDTO> pickFactsForReceived(String receivedPeriod, String orderNo,
                                                                           String contractNo) {
        java.util.List<PerformanceFactSummaryDTO> candidates = filterFactsUpTo(
            loadUnsettledExpectFacts(orderNo, contractNo), receivedPeriod);
        if (candidates.isEmpty()) {
            return candidates;
        }
        java.util.List<PerformanceFactSummaryDTO> receivedRows = approvedRealFactsOfMonth(receivedPeriod, orderNo, contractNo);
        if (receivedRows.isEmpty()) {
            return candidates;
        }
        java.util.Set<Integer> receivedSigns = receivedRows.stream()
            .map(r -> r.getAmount().signum())
            .collect(java.util.stream.Collectors.toSet());
        java.util.Set<Integer> enabledSigns = new java.util.HashSet<>(receivedSigns);
        // 补收识别（2026-11-03）：到账月无同向新签事实、且该业务键此前已发生退单（负向新签）时，
        // 该月正向到账属于「退多后退回来的补收」，不自动结佣，避免把旧期间未结佣新签重挂到补收月。
        if (enabledSigns.contains(1) && isPositiveSupplement(receivedPeriod, orderNo, contractNo)) {
            enabledSigns.remove(1);
            if (!enabledSigns.contains(-1)) {
                log.info("[结佣-实收驱动] 补收不自动结佣：period={}, contractNo={}, orderNo={}",
                    receivedPeriod, contractNo, orderNo);
                return java.util.List.of();
            }
        }
        return candidates.stream()
            .filter(e -> enabledSigns.contains(e.getAmount().signum()))
            .toList();
    }

    /**
     * 补收判定：到账月无同向（正向）新签事实，且该业务键在到账月及之前已发生退单（负向新签事实）。
     * 正常分期到账（无退单）不判补收，仍按实收月自动发起。
     */
    private boolean isPositiveSupplement(String receivedPeriod, String orderNo, String contractNo) {
        String bizKey = bizKeyOf(orderNo, contractNo);
        if (bizKey == null) {
            return false;
        }
        boolean hasPositiveInMonth = false;
        boolean hasRefundBefore = false;
        for (PerformanceFactSummaryDTO fact :
                performanceQueryPort.findActiveByBizKeys(java.util.List.of(bizKey), FACT_TYPE_EXPECT)) {
            String p = StringUtils.trimToNull(fact.getPeriod());
            if (p == null || fact.getAmount() == null || p.compareTo(receivedPeriod) > 0) {
                continue;
            }
            int sign = fact.getAmount().signum();
            if (p.equals(receivedPeriod) && sign > 0) {
                hasPositiveInMonth = true;
            }
            if (sign < 0) {
                hasRefundBefore = true;
            }
        }
        return !hasPositiveInMonth && hasRefundBefore;
    }

    /** 该业务键在指定实收月、已审批通过（或导入即确认）的实收明细行 */
    private java.util.List<PerformanceFactSummaryDTO> approvedRealFactsOfMonth(String receivedPeriod, String orderNo,
                                                                              String contractNo) {
        String bizKey = bizKeyOf(orderNo, contractNo);
        if (bizKey == null) {
            return java.util.Collections.emptyList();
        }
        java.util.List<PerformanceFactSummaryDTO> rows = new java.util.ArrayList<>();
        for (PerformanceFactSummaryDTO f :
                performanceQueryPort.findActiveByBizKeys(java.util.List.of(bizKey), FACT_TYPE_REAL)) {
            if (!receivedPeriod.equals(StringUtils.trimToNull(f.getPeriod())) || f.getAmount() == null) {
                continue;
            }
            // 与 §3.2 同口径：有实收单的须已审批；无单据的历史导入行（有批次）视为已确认
            boolean approved = f.getReceivedApplyId() != null
                ? "APPROVED".equals(f.getReceivedStatus())
                : f.getBatchId() != null;
            if (approved && f.getAmount().signum() != 0) {
                rows.add(f);
            }
        }
        return rows;
    }

    /** 截止月过滤：只保留归属月 ≤ cutPeriod 的新签事实（归属月为空的事实不参与） */
    private java.util.List<PerformanceFactSummaryDTO> filterFactsUpTo(
            java.util.List<PerformanceFactSummaryDTO> facts, String cutPeriod) {
        java.util.List<PerformanceFactSummaryDTO> kept = new java.util.ArrayList<>(facts.size());
        for (PerformanceFactSummaryDTO f : facts) {
            String ep = StringUtils.trimToNull(f.getPeriod());
            if (ep != null && ep.compareTo(cutPeriod) <= 0) {
                kept.add(f);
            }
        }
        return kept;
    }

    /**
     * 人工发起（单发/批量）：把截止月及之前**全部未结佣新签（跨期正负）合并成一张结佣单**。
     * <p>
     * 场景：二手买卖不自动发起，业务员想留到下月一起结；或退单已全部到账后再统一冲减。
     * 期间 = 用户选定期间（未选则当前月）；净额为 0（正负相抵，如全额退单）时不建单、返回空列表。
     * 与自动发起不同，这里保留「该订单实收均已审批」前置校验（人工发起须实收确认后再结佣）。
     *
     * @param period     结佣期间 YYYY-MM（可空，空则当前月）
     * @param contractNo 合同号（可空，空则退订单号）
     * @param orderNo    订单号（业务锚点）
     * @param operatorId 发起人 ID
     * @return 已提交的结佣申请单（净额为 0 时为空列表）
     */
    @Transactional(rollbackFor = Exception.class)
    public java.util.List<CommissionApplication> applyMerged(String period, String contractNo, String orderNo,
                                                             Long operatorId) {
        String cutPeriod = resolveApplyPeriod(period);
        java.util.List<PerformanceFactSummaryDTO> facts =
            filterFactsUpTo(loadUnsettledExpectFacts(orderNo, contractNo), cutPeriod);
        if (facts.isEmpty()) {
            throw new ServiceException("该合同/订单没有可结佣的新签业绩（已结佣或无新签）");
        }
        if (sumAmounts(facts).signum() == 0) {
            // 全额退单：正负新签净额为 0，无需结佣（不生成 0 元结佣单）
            return java.util.List.of();
        }
        return java.util.List.of(
            createSubmittedForFacts(cutPeriod, contractNo, orderNo, operatorId, facts, false, false));
    }

    /**
     * 按指定的新签事实集合发起并提交结佣（自动/人工共用）。
     * <p>
     * 与 {@link #doApplyFromBizKey} 的差异：
     * <ul>
     *   <li>明细只取传入的事实集合，不再跨期全量加载（期间由调用方决定，不必等于新签归属月）；</li>
     *   <li>自动发起跳过「该订单所有实收均已审批」整单前置——事件本身已代表所需实收单已审批，
     *       避免被其它待审实收押后；人工发起保留该校验。</li>
     * </ul>
     */
    private CommissionApplication createSubmittedForFacts(String period, String contractNo, String orderNo,
                                                          Long operatorId,
                                                          java.util.List<PerformanceFactSummaryDTO> facts,
                                                          boolean skipReceivedApprovedCheck,
                                                          boolean systemInitiated) {
        String bizKey = bizKeyOf(orderNo, contractNo);
        if (bizKey == null) {
            throw new ServiceException("合同号/订单号不能为空");
        }
        checkPeriodOpen(period, "发起结佣");
        BatchApplyContext ctx = new BatchApplyContext();
        loadApplicationsBatch(period, java.util.List.of(bizKey), ctx);
        // 实收事实（跨期）：仅用于合同快照与串单校验，不参与金额。
        // 有订单号走 (订单号, 合同号) 双键精确，无订单号才退合同号口径（与单发一致）
        java.util.List<PerformanceFactSummaryDTO> realFacts = StringUtils.isNotBlank(orderNo)
            ? performanceQueryPort.findActiveByBizKey(null, orderNo.trim(),
                StringUtils.trimToNull(contractNo), FACT_TYPE_REAL)
            : performanceQueryPort.findActiveByContract(null, contractNo, FACT_TYPE_REAL);
        ctx.factsMap.put(bizKey, realFacts);
        // 应收金额取本次参与结佣的新签净额，与结佣单明细合计一致
        ctx.expectedAmounts.put(bizKey, sumAmounts(facts));
        ctx.groupFacts = facts;
        ctx.skipReceivedApprovedCheck = skipReceivedApprovedCheck;
        return apply(period, bizKey, operatorId, false, ctx, systemInitiated);
    }

    /** 业务键归一：订单号优先，无订单号退合同号 */
    private String bizKeyOf(String orderNo, String contractNo) {
        return StringUtils.isNotBlank(orderNo) ? orderNo.trim() : StringUtils.trimToNull(contractNo);
    }

    /**
     * 加载该业务键全部未结佣新签事实（跨期，不按发起月截断），已剔除被其它结佣单占用的事实。
     * <p>
     * 业务键匹配：合同号+订单号同传时双键精确、未命中按双侧闸门退化合同号；仅传其一时按
     * order_no/contract_no 双列 OR 宽捞，与批量发起的键口径保持一致。
     */
    private java.util.List<PerformanceFactSummaryDTO> loadUnsettledExpectFacts(String orderNo, String contractNo) {
        String on = StringUtils.trimToNull(orderNo);
        String cn = StringUtils.trimToNull(contractNo);
        java.util.List<PerformanceFactSummaryDTO> expects;
        if (on != null && cn != null) {
            // 合同号/订单号同传：双键精确优先，未命中时端口内按双侧闸门退化按合同号匹配。
            // 不能只用订单号做业务键宽捞——贝壳新签 order_no 误填合同号时（两列都是合同号）
            // 用真实订单号永远捞不到，人工发起会被误判为「无可结佣新签」（2026-10-31）
            expects = performanceQueryPort.findActiveByBizKey(null, on, cn, FACT_TYPE_EXPECT);
        } else {
            String bizKey = on != null ? on : cn;
            expects = bizKey == null
                ? java.util.Collections.emptyList()
                : performanceQueryPort.findActiveByBizKeys(java.util.List.of(bizKey), FACT_TYPE_EXPECT);
        }
        java.util.Map<Long, PerformanceFactSummaryDTO> byId = new java.util.LinkedHashMap<>();
        for (PerformanceFactSummaryDTO e : expects) {
            if (e.getFactId() == null || e.getEmployeeId() == null
                || e.getAmount() == null || e.getAmount().signum() == 0) {
                continue;
            }
            byId.putIfAbsent(e.getFactId(), e);
        }
        if (!byId.isEmpty()) {
            java.util.List<Long> settledFactIds = itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
                    .select(CommissionItem::getPerformanceFactId)
                    .in(CommissionItem::getPerformanceFactId, byId.keySet())
                    .ne(CommissionItem::getStatus, ItemStatus.REVERSED))
                .stream()
                .map(CommissionItem::getPerformanceFactId)
                .filter(Objects::nonNull)
                .toList();
            settledFactIds.forEach(byId::remove);
        }
        return new java.util.ArrayList<>(byId.values());
    }

    /**
     * 单发发起/提交实现（人工与系统自动发起共用）。
     *
     * @param systemInitiated true = 实收审批通过事件触发的系统自动发起：
     *                        申请人节点以操作人身份办理、不做总监发起自动过节点；
     *                        false = 业务人员手工发起
     */
    private CommissionApplication doApplyFromBizKey(String period, String contractNo, String orderNo,
                                                    Long operatorId, boolean systemInitiated) {
        // 业务键以订单号为准；合同号可空（一手房/家装荐客等无合同号业务）
        String bizKey = StringUtils.isNotBlank(orderNo) ? orderNo.trim() : StringUtils.trimToNull(contractNo);
        if (bizKey == null) {
            throw new ServiceException("合同号/订单号不能为空");
        }
        // 结佣期间留空 = 结佣全部未结佣业绩并落账当前月（2026-10-25 定稿）
        period = resolveApplyPeriod(period);
        checkPeriodOpen(period, "发起结佣");
        // ctx 各 Map（申请单/事实/应收）统一按 bizKey 索引，
        // 5 参 apply 与 createApplicationWithItems 无需感知输入是合同号还是订单号
        BatchApplyContext ctx = new BatchApplyContext();
        // 活跃申请单一次预查（P1：原 apply 与 createApplicationWithItems 各查一次）；
        // 输入为订单号时归组自动命中 order_no 索引
        loadApplicationsBatch(period, List.of(bizKey), ctx);
        // 实收事实：跨期查找（period 传 null），发起月不必与实收月一致。
        // 有订单号走 (orderNo AND contractNo) 双键精确，只装该订单实收行，绝不串同合同他订单；
        // 无订单号退合同号 OR 口径（多订单时由 createApplicationWithItems 内防串单校验拒绝）
        List<PerformanceFactSummaryDTO> realFacts = StringUtils.isNotBlank(orderNo)
            ? performanceQueryPort.findActiveByBizKey(null, orderNo.trim(), StringUtils.trimToNull(contractNo), FACT_TYPE_REAL)
            : performanceQueryPort.findActiveByContract(null, contractNo, FACT_TYPE_REAL);
        ctx.factsMap.put(bizKey, realFacts);
        // 应收金额：跨期口径一次查（命中才入 ctx，未命中由 createApplicationWithItems 走宽捞+退化）
        BigDecimal expect = performanceQueryPort
            .sumExpectAmountsByKeysCrossPeriod(java.util.List.of(bizKey)).get(bizKey);
        if (expect != null) {
            ctx.expectedAmounts.put(bizKey, expect);
        }
        return apply(period, bizKey, operatorId, false, ctx, systemInitiated);
    }

    /**
     * 发起结佣并提交审批。
     *
     * @param skipDeptScope 是否跳过门店数据权限校验。批量发起时门店权限已在 HTTP 线程的同步阶段
     *                      逐个校验过；异步线程无 Sa-Token 上下文，而门店校验查询的部门表带
     *                      {@code @DataPermission}，拦截器取登录态会抛 SaTokenContextException，
     *                      故异步路径必须跳过（不构成越权：同步阶段已过滤）。
     * @param ctx           批量上下文（预加载的应收/事实/申请单），null 时走单合同路径逐单查；
     *                      非 null 时跳过 checkPeriodOpen（批量入口已查）、复用预加载的活跃单和事实
     */
    @Transactional(rollbackFor = Exception.class)
    public CommissionApplication apply(String period, String contractNo, Long operatorId,
                                       boolean skipDeptScope, BatchApplyContext ctx) {
        return apply(period, contractNo, operatorId, skipDeptScope, ctx, false);
    }

    /**
     * 发起结佣并提交审批（系统自动发起标记重载）。
     *
     * @param systemInitiated true = 实收审批通过事件自动发起：不做总监发起自动过节点，
     *                        流程首节点以 operatorId 身份办理
     */
    @Transactional(rollbackFor = Exception.class)
    public CommissionApplication apply(String period, String contractNo, Long operatorId,
                                       boolean skipDeptScope, BatchApplyContext ctx, boolean systemInitiated) {
        String applyPeriod = resolveApplyPeriod(period);
        // 批量入口已查过封账状态，跳过（P1：N→1 次）
        if (ctx == null) {
            checkPeriodOpen(applyPeriod, "发起结佣");
        }
        period = applyPeriod;

        // 驳回/作废均为终态（明细已冲销、事实已释放），不参与幂等判断；重新发起直接新建单。
        // SUBMITTED/APPROVED/LOCKED 属重复发起，直接拒绝（草稿态已取消，不存在「已建未提交」的单）
        CommissionApplication active = ctx != null
            ? ctx.activeApps.get(contractNo)
            : findActiveApplication(period, contractNo);
        if (active != null) {
            throw new ServiceException("合同 " + contractNo + " " + period
                + " 月已存在" + active.getStatus().getDesc() + "申请单（" + active.getApplyNo() + "），请勿重复发起");
        }
        CommissionApplication application = createApplicationWithItems(period, contractNo, operatorId, ctx);
        submit(application, operatorId, systemInitiated);
        return application;
    }

    /**
     * 按合同号批量发起结佣（CompletableFuture 挂起等待，线程池逐单处理）。
     * <p>去重合同号，逐张发起并提交审批。已有未完结单（SUBMITTED/APPROVED/LOCKED）跳过；
     * 驳回/作废为终态，重新发起直接新建单。单合同失败不阻断整批。
     * <p>期间口径：结佣期间由发起人在弹窗手动选择（必传 YYYY-MM），不再自动取当前月；
     * 实收事实跨期查找——6 月实收 10 月发起即归属 10 月结佣，不按实收日期定期间。
     *
     * @param period      结佣归属月（必传，发起人选择）
     * @param contractNos 合同号列表（允许重复，内部去重）
     * @param operatorId  发起人 ID
     * @return 批量发起结果
     */
    public CompletableFuture<CommissionBatchResultVo> batchApplyByContract(
            String period, List<String> contractNos, Long operatorId) {
        // 结佣期间可选：留空 = 结佣全部未结佣业绩并落账到当前月（2026-10-25 定稿）
        final String applyPeriod = resolveApplyPeriod(period);
        if (contractNos == null || contractNos.isEmpty()) {
            throw new ServiceException("合同号列表不能为空");
        }
        LinkedHashSet<String> deduped = new LinkedHashSet<>();
        for (String c : contractNos) {
            if (c != null && !c.trim().isEmpty()) {
                deduped.add(c.trim());
            }
        }
        if (deduped.isEmpty()) {
            throw new ServiceException("合同号列表不能为空");
        }
        checkPeriodOpen(applyPeriod, "批量发起结佣");
        // 在 HTTP 线程捕获本次请求的 token：异步线程无 Sa-Token 上下文，
        // 需在线程内安装携带该 token 的 Mock 上下文（会话仍从 Redis 读取），
        // 否则流程发起人变量(initiator)为空、总监发起无法自动过总监节点、数据权限拦截报错
        String tokenName = SaManager.getConfig().getTokenName();
        String tokenValue = ServletUtils.getRequest().getHeader(tokenName);
        // 批量上下文：同步阶段缓存事实（避免 doApply 重复查）、预加载应收金额（避免逐单全表查）
        BatchApplyContext ctx = new BatchApplyContext();
        // 应收金额一次性加载：跨月口径，以用户输入的业务键直接匹配（不依赖实收期间）。
        // 输入是订单号时直接命中；输入是合同号时键不匹配，下方按展开后的订单键逐单退化补算
        ctx.expectedAmounts.putAll(performanceQueryPort.sumExpectAmountsByKeysCrossPeriod(deduped));
        LinkedHashSet<String> myContracts = new LinkedHashSet<>();
        CommissionBatchResultVo syncResult = new CommissionBatchResultVo();
        // 事实一次批量加载（P0：原逐合同 N 次串行查询 → 分片批量，100 合同约省数秒）；
        // 跨期查找口径与单发一致（period 传 null）：发起月不必与实收月一致
        List<String> keyList = new ArrayList<>(deduped);
        // 订单号→该订单实收事实（跨分片累积）：合同号输入展开其下全部订单后，按订单键取事实子集
        Map<String, List<PerformanceFactSummaryDTO>> factsByOrder = new HashMap<>();
        for (int from = 0; from < keyList.size(); from += IN_KEYS_CHUNK) {
            List<String> chunkKeys = keyList.subList(from, Math.min(from + IN_KEYS_CHUNK, keyList.size()));
            List<PerformanceFactSummaryDTO> rows;
            try {
                rows = performanceQueryPort.findActiveByBizKeys(chunkKeys, FACT_TYPE_REAL);
            } catch (ServiceException e) {
                syncResult.getSkippedContracts().addAll(chunkKeys);
                log.warn("[结佣-批量发起] {} 个合同事实批量查询失败，整片跳过：{}", chunkKeys.size(), e.getMessage());
                continue;
            }
            // 归组：order_no IN / contract_no IN 双列命中，一行可归多个输入键组，
            // 与逐键 findActiveByContract（contract_no = ? OR order_no = ?）语义一致
            Map<String, List<PerformanceFactSummaryDTO>> grouped = new HashMap<>();
            for (PerformanceFactSummaryDTO row : rows) {
                if (row.getOrderNo() != null) {
                    factsByOrder.computeIfAbsent(row.getOrderNo(), k -> new ArrayList<>()).add(row);
                    if (deduped.contains(row.getOrderNo())) {
                        grouped.computeIfAbsent(row.getOrderNo(), k -> new ArrayList<>()).add(row);
                    }
                }
                if (row.getContractNo() != null && deduped.contains(row.getContractNo())) {
                    grouped.computeIfAbsent(row.getContractNo(), k -> new ArrayList<>()).add(row);
                }
            }
            // 输入键 → 实际发起的订单键集合（2026-10-12）：
            //  · 输入本身是订单号（事实中存在 order_no=输入键）→ 只发起该订单，防同批合同号串入；
            //  · 输入是合同号 → 展开为该合同下全部订单，逐张发起（同合同多订单各结各的佣）；
            //  · 无实收事实 → 保留原键，进入异步后由 apply 报「无实收记录」计入失败。
            for (String key : chunkKeys) {
                List<PerformanceFactSummaryDTO> facts = grouped.getOrDefault(key, Collections.emptyList());
                if (facts.isEmpty()) {
                    ctx.factsMap.putIfAbsent(key, Collections.emptyList());
                    myContracts.add(key);
                    continue;
                }
                boolean inputIsOrder = facts.stream()
                    .anyMatch(f -> key.equals(f.getOrderNo()));
                LinkedHashSet<String> targets = new LinkedHashSet<>();
                if (inputIsOrder) {
                    targets.add(key);
                } else {
                    for (PerformanceFactSummaryDTO f : facts) {
                        if (StringUtils.isNotBlank(f.getOrderNo())) {
                            targets.add(f.getOrderNo());
                        }
                    }
                    // 事实行全部缺订单号的脏数据：无法按订单展开，保留原键走防串单/报错路径
                    if (targets.isEmpty()) {
                        targets.add(key);
                    }
                }
                for (String target : targets) {
                    List<PerformanceFactSummaryDTO> targetFacts = key.equals(target)
                        ? facts : factsByOrder.getOrDefault(target, Collections.emptyList());
                    // 空键也占位：createApplicationWithItems 以 containsKey 短路复用缓存
                    ctx.factsMap.putIfAbsent(target, targetFacts);
                    // 宽捞应收未命中的订单键：用实收事实 (订单号, 合同号) 对退化补算
                    // （「贝壳新签 order_no 误填成合同号」场景宽捞键=实收订单号，新签行两列都是合同号）
                    if (!ctx.expectedAmounts.containsKey(target) && !targetFacts.isEmpty()) {
                        ctx.expectedAmounts.put(target, sumExpectDegraded(targetFacts.get(0)));
                    }
                    // 发起结佣不再校验合同部门归属：合同本身无门店属性，部门归属取决于明细下人员。
                    myContracts.add(target);
                }
            }
        }
        // total 以展开后的订单数为准（查询失败整片跳过的输入键计入 skip，不占 total）
        int totalTargets = myContracts.size();
        syncResult.setTotal(totalTargets);
        syncResult.setSkipped(syncResult.getSkippedContracts().size());
        log.info("[结佣-批量发起] period={}, 输入={}, 展开订单={}, skipped={}, operator={}",
            applyPeriod, deduped.size(), totalTargets, syncResult.getSkipped(), operatorId);
        final CommissionBatchResultVo preResult = syncResult;
        return CompletableFuture.supplyAsync(
            () -> runWithOperatorToken(tokenName, tokenValue, () -> {
                CommissionBatchResultVo asyncResult = doBatchApply(applyPeriod, myContracts, operatorId, ctx);
                preResult.getSkippedContracts().forEach(asyncResult.getSkippedContracts()::add);
                asyncResult.setTotal(preResult.getTotal());
                asyncResult.setSkipped(asyncResult.getSkippedContracts().size());
                return asyncResult;
            }), taskExecutor);
    }

    /**
     * 为异步线程安装携带操作人 token 的 Sa-Token Mock 上下文，执行完毕后清理。
     * <p>
     * 线程池线程本身无 HTTP 请求，{@code StpUtil} 取不到会话。安装后 LoginHelper、
     * 工作流发起链路（initiator/initiatorDeptId 变量、办理人）、数据权限拦截器、
     * 总监发起自动审批等行为与 HTTP 线程完全一致；会话数据仍统一从 Redis 读取，无伪造登录。
     */
    private <T> T runWithOperatorToken(String tokenName, String tokenValue, java.util.function.Supplier<T> action) {
        SaRequestForMock mockRequest = new SaRequestForMock();
        if (StringUtils.isNotBlank(tokenValue)) {
            mockRequest.headerMap.put(tokenName, tokenValue);
        }
        SaManager.getSaTokenContext().setContext(mockRequest, new SaResponseForMock(), new SaStorageForMock());
        try {
            return action.get();
        } finally {
            SaManager.getSaTokenContext().clearContext();
        }
    }

    /**
     * 逐张发起（线程池执行，CompletableFuture 供应方）。
     * 通过 SpringUtils.getBean 走代理调 apply，确保 @Transactional 生效。
     * 调用前已由 {@link #runWithOperatorToken} 安装操作人 Sa-Token Mock 上下文，
     * 流程发起、总监自动审批、监听器等行为与 HTTP 线程单个发起一致。
     * <p>
     * 多线程分片：合同之间无交集，按 50 个一组分片并行发起。
     *
     * @param ctx 批量上下文（预加载的应收/事实/申请单），null 时走单合同路径逐单查
     */
    private CommissionBatchResultVo doBatchApply(String period, LinkedHashSet<String> contractNos,
                                        Long operatorId, BatchApplyContext ctx) {
        CommissionApplicationService self = SpringUtils.getBean(CommissionApplicationService.class);
        CommissionBatchResultVo result = new CommissionBatchResultVo();
        result.setTotal(contractNos.size());
        // 批量预查：一条 IN 查询取所有合同当期活跃申请单（P1：N×3→1 次）
        if (ctx != null) {
            loadApplicationsBatch(period, contractNos, ctx);
        }
        List<String> contractList = new ArrayList<>(contractNos);
        // 按 50 个一组分片并行
        int chunkSize = 50;
        List<List<String>> chunks = new ArrayList<>();
        for (int i = 0; i < contractList.size(); i += chunkSize) {
            chunks.add(contractList.subList(i, Math.min(i + chunkSize, contractList.size())));
        }
        List<CompletableFuture<CommissionBatchResultVo>> futures = chunks.stream()
            .map(chunk -> CompletableFuture.supplyAsync(
                () -> doBatchApplyChunk(period, chunk, operatorId, ctx, self), taskExecutor))
            .toList();
        for (CompletableFuture<CommissionBatchResultVo> f : futures) {
            try {
                CommissionBatchResultVo chunkResult = f.join();
                result.getSuccessContracts().addAll(chunkResult.getSuccessContracts());
                result.getSkippedContracts().addAll(chunkResult.getSkippedContracts());
                result.getFailedContracts().addAll(chunkResult.getFailedContracts());
            } catch (Exception e) {
                log.error("[结佣-批量发起] 分片处理异常", e);
            }
        }
        result.setSuccess(result.getSuccessContracts().size());
        result.setSkipped(result.getSkippedContracts().size());
        result.setFailed(result.getFailedContracts().size());
        log.info("[结佣-批量发起] period={}, 分片={}, 成功={}, 跳过={}, 失败={}",
            period, chunks.size(), result.getSuccess(), result.getSkipped(), result.getFailed());
        return result;
    }

    /** 单分片发起 */
    private CommissionBatchResultVo doBatchApplyChunk(String period, List<String> contractNos,
                                                       Long operatorId, BatchApplyContext ctx,
                                                       CommissionApplicationService self) {
        CommissionBatchResultVo result = new CommissionBatchResultVo();
        for (String contractNo : contractNos) {
            try {
                // 人工发起口径：该合同/订单截止月及之前全部未结佣新签合并成一张结佣单
                // （净额为 0 = 全额退单时返回空列表，计入跳过）
                java.util.List<CommissionApplication> apps =
                    self.applyMerged(period, contractNo, null, operatorId);
                if (apps.isEmpty()) {
                    result.getSkippedContracts().add(contractNo);
                } else {
                    result.getSuccessContracts().add(contractNo);
                    result.setGeneratedApplications(result.getGeneratedApplications() + apps.size());
                }
            } catch (ServiceException e) {
                // 业务拒绝（该合同各归属月组均已结佣/已存在活跃单/封账等）：计入跳过
                result.getSkippedContracts().add(contractNo);
                log.info("[结佣-批量发起] 合同 {} 跳过：{}", contractNo, e.getMessage());
            } catch (Exception e) {
                result.getFailedContracts().add(contractNo);
                log.warn("[结佣-批量发起] 合同 {} 发起失败：{}", contractNo, e.getMessage());
            }
        }
        return result;
    }

    /**
     * 构建结佣申请单 + 明细（不含封账校验与提交，由调用方保证/决定；人工发起与
     * 实收审批通过自动建单共用）。幂等：已有活跃单抛 ServiceException（调用方自行吞掉跳过）。
     * <p>
     * 明细口径（2026-09-27 定稿）：明细源 = 该合同跨月 ACTIVE 新签事实逐行，
     * 金额 = 事实当前值（调整后），绑新签事实 ID；实收事实仅用于 §3.2 审批校验与合同快照。
     *
     * @param ctx 批量上下文，非 null 时复用预加载的活跃单/事实/应收金额，跳过逐单查
     */
    @Transactional(rollbackFor = Exception.class)
    public CommissionApplication createApplicationWithItems(String period, String contractNo, Long operatorId,
                                                            BatchApplyContext ctx) {
        // 幂等检查：从 ctx 取预加载的活跃单，避免逐单查（P1）
        CommissionApplication existing = ctx != null
            ? ctx.activeApps.get(contractNo)
            : findActiveApplication(period, contractNo);
        if (existing != null) {
            if (existing.getStatus() == ApplicationStatus.APPROVED
                || existing.getStatus() == ApplicationStatus.LOCKED) {
                throw new ServiceException("合同 " + contractNo + " " + period
                    + " 月结佣已审批锁定，不再支持新增或变更");
            }
            throw new ServiceException("合同 " + contractNo + " " + period
                + " 月已存在" + existing.getStatus().getDesc() + "申请单（" + existing.getApplyNo() + "），请勿重复发起");
        }

        // 拉取该合同 ACTIVE 实收事实：从 ctx 复用同步阶段缓存，避免重复查（P0）；
        // 跨期查找（period 传 null）：实收月可与发起月不同（6 月实收 8 月发起）
        List<PerformanceFactSummaryDTO> facts = ctx != null && ctx.factsMap.containsKey(contractNo)
            ? ctx.factsMap.get(contractNo)
            : performanceQueryPort.findActiveByContract(null, contractNo, FACT_TYPE_REAL);
        List<PerformanceFactSummaryDTO> nonZeroFacts = filterNonZero(facts);
        if (nonZeroFacts.isEmpty()) {
            throw new ServiceException("合同 " + contractNo
                + " 无实收记录，暂不能发起结佣（实收审批通过后方可结佣）");
        }

        // 不再按合同整体拦截「已退单」：退单/导入红冲会生成负数实收与负数新签，负向结佣本身
        // 就是合法的冲减单；「是否还有可结佣内容」统一由事实级未结佣校验（loadExpectItemFacts /
        // assertFactsNotSettled）判定，已全额结佣且已冲减的合同自然无未结佣事实而报错。

        // 同合同多订单防串单：实收事实跨多个订单号时禁止按合同号整包建单（2026-10-12）
        assertSingleOrderScope(nonZeroFacts, contractNo);

        // 新签已调整但实收未调整时拦截发起（2026-10-15 规则④：新签调整不自动联动实收的场景
        // ——含新增角色人/人员不匹配/新签小于实收——实收缺口须人工实收调整补齐后方可结佣）
        assertReceivedLinkedBeforeApply(nonZeroFacts, contractNo);

        // 员工归属：明细数据源为跨月新签事实（导入未匹配即拦截，必有人），无需兜底补齐

        // 合同快照（订单号/房源/签约时间取事实聚合值；跨门店合作单 dept_id 留空）
        PerformanceFactSummaryDTO first = nonZeroFacts.get(0);
        String orderNo = null;
        String propertyAddress = null;
        LocalDateTime businessDate = null;
        Set<Long> deptIds = new HashSet<>();
        for (PerformanceFactSummaryDTO f : nonZeroFacts) {
            if (orderNo == null) {
                orderNo = f.getOrderNo();
            }
            if (propertyAddress == null) {
                propertyAddress = f.getPropertyAddress();
            }
            if (f.getBusinessDate() != null
                && (businessDate == null || f.getBusinessDate().isAfter(businessDate))) {
                businessDate = f.getBusinessDate();
            }
            if (f.getDeptId() != null) {
                deptIds.add(f.getDeptId());
            }
        }

        CommissionApplication application = new CommissionApplication();
        application.setApplyNo("CAPP" + LocalDateTime.now().format(APPLY_NO_FORMATTER));
        application.setPeriod(period);
        // 存事实中的真实合同号（用户可能输入订单号，需归一化为 contract_no）
        application.setContractNo(first.getContractNo() != null ? first.getContractNo() : contractNo);
        application.setOrderNo(orderNo);
        application.setPropertyAddress(propertyAddress);
        application.setBusinessDate(businessDate);
        application.setDeptId(deptIds.size() == 1 ? first.getDeptId() : null);
        // 建单即落「审批中」：草稿态已取消（2026-11-01），提交失败时整个发起事务回滚，不留半成品单据
        application.setStatus(ApplicationStatus.SUBMITTED);
        application.setApplicantId(operatorId);
        // 结佣金额口径（2026-10-24 定稿）：**全部未结佣**的新签事实（含负数红冲），
        // 不再「当月优先」——导入退单红冲（8 月收 9 月退、6 月收 7 月退 8 月又补一部分）时，
        // 各期正负未结佣事实必须一并参与，否则旧期间负向事实会被当月正数挤掉而永远结不掉；
        // 已结佣事实已在 loadExpectItemFacts 内剔除，因此全额参与不会重复结佣。
        // 金额 = 新签事实当前值（调整后）；实收事实仅用于 §3.2 审批校验与合同快照
        // 自动发起按「新签归属月」拆单：明细只取本次传入的该组事实；
        // 手工/批量发起（ctx 无组事实）保持原口径（全部未结佣新签，跨期正负一并参与）
        List<PerformanceFactSummaryDTO> itemFacts = ctx != null && ctx.groupFacts != null
            ? ctx.groupFacts
            : loadExpectItemFacts(nonZeroFacts, period);
        if (itemFacts.isEmpty()) {
            throw new ServiceException(
                "合同 " + contractNo + " " + period + " 月的新签业绩全部为 0 或缺失，无结佣明细可生成");
        }
        // §3.2 前置校验：仅可对实收审批通过的业绩发起结佣。
        // 历史导入放行：实收审批流程上线前，导入批次归档即产生 ACTIVE 实收事实、从未挂过实收单
        // （received_apply_id 为空但 source_batch_id 非空），此类行按「导入即确认的实收」放行；
        // 有实收单的必须 APPROVED；无批次（系统内手工产生）且无单的仍拦截。
        // 按本次待结佣新签的方向 + 期间过滤（2026-11-03）：分月到账/退单场景下，本次申请期间
        // 之后到账的待审实收（如 8 月补收）不应阻塞 6/7 月结佣；反方向待审实收同样不阻塞。
        // 到账是否足够由 assertReceivedCoversExpect 按同向、已审批口径把关。
        if (ctx == null || !ctx.skipReceivedApprovedCheck) {
            java.util.Set<Integer> scopeSigns = new java.util.HashSet<>();
            for (PerformanceFactSummaryDTO fact : itemFacts) {
                if (fact.getAmount() != null && fact.getAmount().signum() != 0) {
                    scopeSigns.add(fact.getAmount().signum());
                }
            }
            // 期间上界取本次结佣新签的最大归属月（不选期间合并时单据期间可能是当前月，
            // 但真正参与结佣的新签最晚到 7 月，之后到账的 8 月补收不应阻塞）
            String scopePeriod = itemFacts.stream()
                .map(PerformanceFactSummaryDTO::getPeriod)
                .filter(java.util.Objects::nonNull)
                .max(String::compareTo)
                .orElse(null);
            List<String> unapproved = nonZeroFacts.stream()
                .filter(f -> f.getAmount() != null && scopeSigns.contains(f.getAmount().signum()))
                .filter(f -> scopePeriod == null || f.getPeriod() == null
                    || f.getPeriod().compareTo(scopePeriod) <= 0)
                .filter(f -> {
                    if (f.getReceivedApplyId() != null) {
                        return !"APPROVED".equals(f.getReceivedStatus());
                    }
                    return f.getBatchId() == null;
                })
                .map(f -> "事实" + f.getFactId() + "("
                    + (f.getReceivedStatus() == null ? "未发起实收审批" : f.getReceivedStatus()) + ")")
                .distinct()
                .toList();
            if (!unapproved.isEmpty()) {
                throw new ServiceException("合同 " + contractNo + " 的实收业绩尚未完成实收审批（§3.2），"
                    + "不能发起结佣；未通过明细：" + unapproved);
            }
        }
        // 实收覆盖校验：待结佣新签合计必须已被 ACTIVE 实收合计覆盖，防止「实收小于新签」仍发起结佣
        assertReceivedCoversExpect(itemFacts, nonZeroFacts, contractNo);
        // 事实占用预检：新签事实已被他单非 REVERSED 明细绑定时友好拦截
        // （库 uk_citem_fact_active 部分唯一索引兜底，并发/漏网场景由 insertBatch catch 二次兜底）
        assertFactsNotSettled(itemFacts, null, contractNo);
        application.setItemCount(itemFacts.size());
        // 结佣金额合计 = Σ明细金额（新签口径，与 expectedAmount 同基数；
        // 到账是否覆盖新签已由实收域按合同维度判定，此处到账金额不参与计算）
        application.setTotalAmount(sumAmounts(itemFacts));
        // 应收金额：跨月口径（该合同/订单全部月份新签合计），与建单分流判定基数一致；
        // 从 ctx 取预加载值，避免逐单全表查（P0）；ctx 未命中走现场宽捞+退化（见 resolveExpectedAmount）
        application.setExpectedAmount(ctx != null && ctx.expectedAmounts.containsKey(contractNo)
            ? ctx.expectedAmounts.get(contractNo)
            : resolveExpectedAmount(contractNo, nonZeroFacts.get(0)));
        application.setAligned(false);
        try {
            applicationMapper.insert(application);
        } catch (DuplicateKeyException e) {
            // 并发发起撞 uk_capp_period_order 部分唯一索引 → 转友好提示
            throw new ServiceException("合同 " + contractNo + " " + period + " 月申请单已由他人发起，请刷新");
        }

        // 批量插入明细：insertBatch 替代逐条 insert（P1：N×K→1 次 round-trip）
        List<CommissionItem> items = new ArrayList<>(itemFacts.size());
        for (PerformanceFactSummaryDTO fact : itemFacts) {
            items.add(buildItem(application, fact, fact.getAmount()));
        }
        try {
            itemMapper.insertBatch(items);
        } catch (DuplicateKeyException e) {
            // 并发漏网（预检后、插入前被他单抢占）→ uk_citem_fact_active，转友好提示
            throw new ServiceException("合同 " + contractNo
                + " 的部分新签业绩刚被其他结佣申请单占用，请刷新后重试；如原单有误请先作废原单");
        }

        log.info("[结佣-发起] 合同申请单已创建：applyNo={}, period={}, contractNo={}, itemCount={}, received={}, expected={}",
            application.getApplyNo(), period, contractNo, application.getItemCount(),
            application.getTotalAmount(), application.getExpectedAmount());
        return application;
    }

    /**
     * 重建结佣明细（新签调整后旧明细全部被冲销时，从当前 ACTIVE 新签事实重新生成）。
     * <p>
     * 场景：用户加角色人/调整金额 → 新签事实 supersede → FACT_REVERSED 把旧结佣明细置 REVERSED；
     * FACT_CREATED 不重建明细（设计如此）。提交前发现单据没有 ACTIVE 明细，
     * 从当前新签事实跨月加载并重建，口径与 {@link #createApplicationWithItems} 一致。
     */
    private void rebuildItems(CommissionApplication application, String period, String contractNo) {
        List<PerformanceFactSummaryDTO> facts =
            performanceQueryPort.findActiveByContract(null, contractNo, FACT_TYPE_REAL);
        List<PerformanceFactSummaryDTO> nonZeroFacts = filterNonZero(facts);
        if (nonZeroFacts.isEmpty()) {
            throw new ServiceException("合同 " + contractNo
                + " 无实收记录，暂不能发起结佣（实收审批通过后方可结佣）");
        }
        // 同合同多订单防串单（与 createApplicationWithItems 同口径，2026-10-12）
        assertSingleOrderScope(nonZeroFacts, contractNo);
        List<PerformanceFactSummaryDTO> itemFacts = loadExpectItemFacts(nonZeroFacts, period);
        if (itemFacts.isEmpty()) {
            throw new ServiceException(
                "合同 " + contractNo + " " + period + " 月的新签业绩全部为 0 或缺失，无结佣明细可生成");
        }
        // 实收覆盖校验（与新建结佣单同口径）：回退重建后的新签合计仍须被实收覆盖
        assertReceivedCoversExpect(itemFacts, nonZeroFacts, contractNo);
        // 事实占用预检：排除本单自身（本单旧明细已全部 REVERSED，不会命中）
        assertFactsNotSettled(itemFacts, application.getId(), contractNo);
        List<CommissionItem> items = new ArrayList<>(itemFacts.size());
        for (PerformanceFactSummaryDTO fact : itemFacts) {
            items.add(buildItem(application, fact, fact.getAmount()));
        }
        try {
            itemMapper.insertBatch(items);
        } catch (DuplicateKeyException e) {
            throw new ServiceException("合同 " + contractNo
                + " 的部分新签业绩已被其他结佣申请单占用，无法重建明细；如原单有误请先作废原单");
        }
        recalcAggregates(application.getId(), null);
        log.info("[结佣-重建明细] 合同 {} {} 月明细已重建：{} 条",
            contractNo, period, itemFacts.size());
    }

    /**
     * 新签调整冲销审批中的结佣单时，在原单上换一条审批流程并按调整后新签金额重建明细（2026-11-01）。
     * <p>
     * 场景：结佣单处于 SUBMITTED（审批中），新签事实 supersede → FACT_REVERSED 把旧明细冲销。
     * 规则：终止旧流程 → 冲销剩余未审批明细 → 按调整后新签事实整单重建 → 启动新流程；
     * 单据状态全程保持 SUBMITTED（草稿态已取消，不再出现「已建未提交」的单据）。
     * <p>
     * 兜底：重建/重提任一环节失败时直接作废该单并冲销全部未审批明细（释放业绩事实），
     * 用户可重新发起；绝不把单据留在无人可处理的中间状态。
     * <p>
     * 时序保证：{@link ApprovalPort#cancel} 走 Warm-Flow 删除链路，同步发 ApprovalEvent(cancel)，
     * Spring {@code @EventListener} 在同事务线程内同步触发 {@link #handleWorkflowEvent}
     * 的 cancel 分支置 CANCELLED + 冲销未审批明细（幂等）。cancel 返回后本方法覆盖回 SUBMITTED
     * 并启动新流程，无异步时序冲突。
     */
    @Transactional(rollbackFor = Exception.class)
    public void revertAndResubmitIfNeeded(Long applicationId, ReversedReason reason) {
        CommissionApplication app = applicationMapper.selectById(applicationId);
        if (app == null) {
            return;
        }
        if (app.getStatus() != ApplicationStatus.SUBMITTED) {
            // APPROVED/LOCKED 明细金额不动（V4.2 §9.2-4），仅重算聚合
            recalcAggregates(applicationId, null);
            return;
        }
        try {
            // 1. 终止旧流程（cancel 回调把单置 CANCELLED 并冲销 PENDING 明细）。
            //    旧流程可能已被上一轮失败操作删除：此时 cancel 会报错，忽略继续在新流程上重提
            if (StringUtils.isNotBlank(app.getProcessInstanceId())) {
                try {
                    approvalPort.cancel(BizType.COMMISSION, applicationId);
                } catch (Exception e) {
                    log.warn("[结佣-审批换流] 终止旧流程失败，忽略继续换流：applyNo={}, reason={}",
                        app.getApplyNo(), e.getMessage());
                }
            }
            CommissionApplication latest = applicationMapper.selectById(applicationId);
            if (latest == null) {
                return;
            }
            // 2. 保留原单并覆盖回 SUBMITTED，清空流程字段等待新流程
            latest.setStatus(ApplicationStatus.SUBMITTED);
            latest.setProcessInstanceId(null);
            latest.setCurrentNode(null);
            latest.setApproverId(null);
            latest.setApproveTime(null);
            int rows = applicationMapper.updateById(latest);
            if (rows == 0) {
                throw new ServiceException("申请单并发冲突，审批换流失败：applicationId=" + applicationId);
            }
            // 3. 冲销剩余未审批明细（cancel 回调可能只覆盖到部分），再按当前新签事实整单重建
            itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
                .eq(CommissionItem::getApplicationId, applicationId)
                .in(CommissionItem::getStatus, ItemStatus.DRAFT, ItemStatus.PENDING)
                .set(CommissionItem::getStatus, ItemStatus.REVERSED)
                .set(reason != null, CommissionItem::getReversedReason, reason));
            rebuildItems(latest, latest.getPeriod(), latest.getContractNo());
            recalcAggregates(applicationId, null);
            // 4. 重建/聚合各自 updateById 已推进 version，必须重新查库再启动新流程
            latest = applicationMapper.selectById(applicationId);
            if (latest == null) {
                return;
            }
            Long operatorId = latest.getApplicantId() != null ? latest.getApplicantId() : 1L;
            submit(latest, operatorId, true, Boolean.TRUE.equals(latest.getAutoInitiated()));
            log.info("[结佣-审批换流] 新签调整后已在原单上重新发起审批：applyNo={}, contractNo={}, period={}",
                latest.getApplyNo(), latest.getContractNo(), latest.getPeriod());
        } catch (Exception e) {
            log.warn("[结佣-审批换流] 重建/重提失败，作废该单释放业绩事实，等待重新发起：applyNo={}, reason={}",
                app.getApplyNo(), e.getMessage());
            voidAndRelease(app);
        }
    }

    /**
     * 作废并释放业绩事实（新签调整换流失败时的兜底）。
     * <p>流程实例可能已被 cancel，再次 cancel 失败直接忽略；明细全部冲销后单据置 CANCELLED，
     * 新签事实释放，用户可重新发起结佣。</p>
     */
    private void voidAndRelease(CommissionApplication app) {
        try {
            if (StringUtils.isNotBlank(app.getProcessInstanceId())) {
                approvalPort.cancel(BizType.COMMISSION, app.getId());
            }
        } catch (Exception e) {
            log.warn("[结佣-兜底作废] 终止流程失败，忽略继续释放明细：applyNo={}, reason={}",
                app.getApplyNo(), e.getMessage());
        }
        itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
            .eq(CommissionItem::getApplicationId, app.getId())
            .ne(CommissionItem::getStatus, ItemStatus.REVERSED)
            .set(CommissionItem::getStatus, ItemStatus.REVERSED)
            .set(CommissionItem::getReversedReason, ReversedReason.APPLICATION_CANCELLED));
        CommissionApplication latest = applicationMapper.selectById(app.getId());
        if (latest == null) {
            return;
        }
        latest.setStatus(ApplicationStatus.CANCELLED);
        latest.setItemCount(0);
        latest.setTotalAmount(BigDecimal.ZERO);
        latest.setCurrentNode(null);
        latest.setProcessInstanceId(null);
        latest.setApproverId(null);
        latest.setApproveTime(null);
        applicationMapper.updateById(latest);
    }

    /**
     * 同合同多订单防串单（2026-10-12）：一个合同号下挂多个实收订单时，结佣必须按订单分别发起。
     * <p>背景：房产金融等业务同一合同号可挂多个订单（如 100015059270 下有 14040462 与
     * JR5101002603141045077）。若用合同号发起，实收事实按「合同号 OR 订单号」会整包拉回
     * 全部订单的实收行，新签明细随之跨订单并入一张单——他单新签被本单占用（uk_citem_fact_active），
     * 他单再发起即唯一约束冲突，且本单结佣金额虚高。实收事实出现多个不同订单号时直接拒绝。
     */
    private void assertSingleOrderScope(List<PerformanceFactSummaryDTO> realFacts, String bizKey) {
        Set<String> orderNos = new LinkedHashSet<>();
        for (PerformanceFactSummaryDTO f : realFacts) {
            if (f != null && StringUtils.isNotBlank(f.getOrderNo())) {
                orderNos.add(f.getOrderNo().trim());
            }
        }
        if (orderNos.size() > 1) {
            throw new ServiceException("合同 " + bizKey + " 下存在多个实收订单（" + String.join("、", orderNos)
                + "），结佣须按订单分别发起，请在发起列表中选择具体订单后提交，勿直接用合同号发起");
        }
    }

    /**
     * 新签已调整但实收未调整时拦截结佣发起（2026-10-15 规则④）。
     * <p>
     * 背景（2026-10-16 起）：新签三类型调整已统一同额联动实收（见
     * {@code PerformanceAdjustServiceImpl.linkReceivedForAdjust}），新单不会再出现
     * 「新签已调整、实收未调整」。本闸门作为历史遗留兜底保留：2026-10-16 之前按旧规则
     * 未联动实收的合同、或整合同无实收导致跳过联动的合同，仍需人工发起实收调整补齐后
     * 再结佣，否则按旧实收口径结出的佣金与新签不一致。
     * <p>
     * 判定口径（与「原值 → 调整后值」展示一致）：业务键（合同号/订单号）的调整前金额合计
     * ≠ 当前 ACTIVE 合计即「实质调整」。新签（PERF_EXPECT）实质调整且实收（PERF_REAL）
     * 未调整 → 拦截。仅同额重复导入（贝壳重推同版本新签）不算调整，直接放行。
     *
     * @param realFacts  本单 ACTIVE 实收事实（非零）
     * @param contractNo 用户输入的合同号/订单号（提示文案用）
     */
    private void assertReceivedLinkedBeforeApply(List<PerformanceFactSummaryDTO> realFacts, String contractNo) {
        Set<String> keys = new LinkedHashSet<>();
        if (StringUtils.isNotBlank(contractNo)) {
            keys.add(contractNo.trim());
        }
        for (PerformanceFactSummaryDTO f : realFacts) {
            if (f == null) {
                continue;
            }
            if (StringUtils.isNotBlank(f.getContractNo())) {
                keys.add(f.getContractNo().trim());
            }
            if (StringUtils.isNotBlank(f.getOrderNo())) {
                keys.add(f.getOrderNo().trim());
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        // 在途新签调整（审批中/已通过未执行）尚未 supersede 事实，链上无 REVERSED 行，
        // 下面的「已调整」口径判不出来；但调整后金额会变，必须先拦下（2026-10-17 TGCF2608393000 漏拦案例）
        // 注意：查询侧对「订单号命中」与「合同号命中且调整单无订单号」分别匹配，
        // 同合同其它订单的订单级调整不会误拦本单（2026-11-22：7202 调整审批中误拦 7209 自动结佣）
        if (performanceQueryPort.hasInflightExpectAdjust(keys)) {
            throw new ServiceException("合同 " + contractNo
                + " 存在审批中的新签调整单，请先完成调整审批（并联动实收）后再发起结佣");
        }
        // 新签「实质调整」判定：调整前金额合计 ≠ 当前 ACTIVE 合计才算已调整。
        // 贝壳重复导入同额新签时旧事实 supersede 为 REVERSED 但金额不变，属假调整，
        // 若按「链上有 REVERSED 即已调整」会要求实收做无意义调整并永久拦截（2026-10-29 修复）
        boolean expectAdjusted = performanceQueryPort.hasSubstantiveAdjust(keys, FACT_TYPE_EXPECT);
        if (!expectAdjusted) {
            return;
        }
        // 实收「已调整」判定：优先看实收链上是否有 REVERSED（原有 supersede 链路）；
        // 业绩划转场景（9 月单 10 月换人）联动建的是“正负成对”的实收新行、没有 REVERSED，
        // 因此同时认可「adjust_id 回链调整单 + 已挂审批通过实收单」的联动行
        boolean realAdjusted = performanceQueryPort.hasReversedChain(keys, FACT_TYPE_REAL)
            || realFacts.stream().anyMatch(f -> f != null
                && f.getAdjustId() != null
                && f.getReceivedApplyId() != null
                && "APPROVED".equals(f.getReceivedStatus()));
        if (!realAdjusted) {
            throw new ServiceException("合同 " + contractNo + " 新签有调整，请进行实收调整后发起");
        }
    }

    /**
     * 新签事实占用预检（2026-10-12）：任一待绑定 ACTIVE 新签事实已被<b>他单</b>非 REVERSED
     * 明细绑定时拒绝建单，提前给出可读提示（库 uk_citem_fact_active 部分唯一索引是最终兜底）。
     *
     * @param excludeApplicationId 重建场景排除本单自身（本单旧明细已 REVERSED）；新建传 null
     */
    private void assertFactsNotSettled(List<PerformanceFactSummaryDTO> itemFacts,
                                       Long excludeApplicationId, String bizKey) {
        List<Long> factIds = itemFacts.stream()
            .map(PerformanceFactSummaryDTO::getFactId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        if (factIds.isEmpty()) {
            return;
        }
        List<CommissionItem> bound = itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
            .select(CommissionItem::getApplicationId)
            .in(CommissionItem::getPerformanceFactId, factIds)
            .ne(CommissionItem::getStatus, ItemStatus.REVERSED)
            .ne(excludeApplicationId != null, CommissionItem::getApplicationId, excludeApplicationId));
        if (bound.isEmpty()) {
            return;
        }
        Set<Long> appIds = bound.stream()
            .map(CommissionItem::getApplicationId)
            .collect(Collectors.toSet());
        List<CommissionApplication> occupiers = applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
            .select(CommissionApplication::getApplyNo, CommissionApplication::getOrderNo, CommissionApplication::getContractNo)
            .in(CommissionApplication::getId, appIds));
        String desc = occupiers.stream()
            .map(a -> a.getApplyNo() + "（订单 "
                + (StringUtils.isNotBlank(a.getOrderNo()) ? a.getOrderNo() : a.getContractNo()) + "）")
            .collect(Collectors.joining("、"));
        throw new ServiceException("业务键 " + bizKey + " 的部分新签业绩已被申请单 " + desc
            + " 结佣占用，不能重复发起；如原申请单发起有误（误用合同号整包发起），请先作废原单，再按订单分别发起");
    }

    /**
     * 结佣明细源（2026-09-27 定稿新签口径）：按实收事实的 (订单号, 合同号) 双键跨月取
     * ACTIVE 新签事实（PERF_EXPECT，每条事实一行，金额=事实当前值即调整后值）。
     * <p>匹配口径与实收建单一致（订单号为唯一业务锚点，2026-10-11）：
     * 双键精确优先；双键未命中时端口内部按双侧闸门（新签事实/实收合同两侧该合同
     * 去重订单号都恰 1）退化按合同号匹配，兼容贝壳新签 order_no 误填成合同号的脏数据；
     * 历史实收行无订单号时回退按合同号双列。同合同多订单时各订单只取自己的新签，
     * 不再按合同号整包拉取（防跨订单串单）。
     * <ul>
     *   <li>金额为 0 的新签行不生成明细（结佣明细不存在 0 金额行）；</li>
     *   <li>空经纪人实收行天然不在此列（实收明细仅展示，不参与任何计算）。</li>
     * </ul>
     */
    private List<PerformanceFactSummaryDTO> loadExpectItemFacts(List<PerformanceFactSummaryDTO> realFacts,
                                                                 String period) {
        // 按 (订单号, 合同号) 去重对逐键取新签：端口内双键精确 → 双侧闸门退化 → 无订单号按合同号
        Map<Long, PerformanceFactSummaryDTO> expectById = new LinkedHashMap<>();
        Set<String> seenPairs = new HashSet<>();
        for (PerformanceFactSummaryDTO f : realFacts) {
            String on = f.getOrderNo() == null ? "" : f.getOrderNo().trim();
            String cn = f.getContractNo() == null ? "" : f.getContractNo().trim();
            if (on.isEmpty() && cn.isEmpty()) {
                continue;
            }
            if (!seenPairs.add(on + '|' + cn)) {
                continue;
            }
            List<PerformanceFactSummaryDTO> expects = performanceQueryPort
                .findActiveByBizKey(null, on.isEmpty() ? null : on, cn.isEmpty() ? null : cn, FACT_TYPE_EXPECT);
            for (PerformanceFactSummaryDTO e : expects) {
                if (e.getFactId() != null) {
                    expectById.putIfAbsent(e.getFactId(), e);
                }
            }
        }
        // 增量结佣（2026-10-21）：排除已被结佣明细绑定的事实。
        // 同一合同跨月再次发起（如 3 月新签 9 月结佣、10 月退单再发起）时，已结佣的历史
        // 事实若继续进入候选，会命中占用预检/uk_citem_fact_active 导致整单无法发起；
        // 此处只结未结佣部分（重建场景本单旧明细已 REVERSED，事实随冲销释放）。
        if (!expectById.isEmpty()) {
            List<Long> settledFactIds = itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
                    .select(CommissionItem::getPerformanceFactId)
                    .in(CommissionItem::getPerformanceFactId, expectById.keySet())
                    .ne(CommissionItem::getStatus, ItemStatus.REVERSED))
                .stream()
                .map(CommissionItem::getPerformanceFactId)
                .filter(Objects::nonNull)
                .toList();
            settledFactIds.forEach(expectById::remove);
        }
        // 结佣金额口径（2026-10-24 定稿）：全部未结佣新签事实（含负数红冲）一并参与，
        // 与列表「未结佣跨期新签净额」同口径；已结佣事实已在上面剔除，不重复结佣
        List<PerformanceFactSummaryDTO> result = new ArrayList<>(expectById.size());
        for (PerformanceFactSummaryDTO e : expectById.values()) {
            // 新签事实必有人（导入未匹配即拦截）；空归属行为防御性过滤
            if (e.getEmployeeId() == null) {
                continue;
            }
            if (e.getAmount() == null || e.getAmount().signum() == 0) {
                continue;
            }
            // 发起月及之前的事实才可结佣（未来期间新签不提前结）；期间为空时不做时间截断
            String ep = e.getPeriod();
            if (period != null && ep != null && ep.compareTo(period) > 0) {
                continue;
            }
            result.add(e);
        }
        result.sort(Comparator.comparing(PerformanceFactSummaryDTO::getPeriod,
            Comparator.nullsLast(Comparator.naturalOrder())));
        return result;
    }

    /**
     * 发起结佣期间解析（2026-10-25 定稿）：留空时默认当前月。
     * <p>留空语义 = 结佣该合同全部未结佣业绩（含跨期正负事实），落账到当前月；
     * 显式选择期间则只结佣该月及之前的事实。</p>
     */
    private String resolveApplyPeriod(String period) {
        String p = StringUtils.trimToNull(period);
        return p != null ? p
            : java.time.YearMonth.now().format(DateTimeFormatter.ofPattern("yyyy-MM"));
    }

    /**
     * 应收金额（跨月口径）：先按业务键宽捞（订单号键只计本订单，合同号键计全合同）；
     * 宽捞未命中（「贝壳新签 order_no 误填成合同号」：宽捞键=实收订单号，新签行两列都是
     * 合同号）退化用实收事实 (订单号, 合同号) 对走双键+双侧闸门求和。
     */
    private BigDecimal resolveExpectedAmount(String bizKey, PerformanceFactSummaryDTO receivedAnchor) {
        BigDecimal hit = performanceQueryPort.sumExpectAmountsByKeysCrossPeriod(java.util.List.of(bizKey))
            .get(bizKey);
        return hit != null ? hit : sumExpectDegraded(receivedAnchor);
    }

    /** 宽捞键未命中时的应收退化补算：按实收事实 (订单号, 合同号) 对跨月求和（端口内双键精确→双侧闸门退化）。 */
    private BigDecimal sumExpectDegraded(PerformanceFactSummaryDTO receivedAnchor) {
        return performanceQueryPort.findActiveByBizKey(null,
                StringUtils.isNotBlank(receivedAnchor.getOrderNo()) ? receivedAnchor.getOrderNo() : null,
                StringUtils.isNotBlank(receivedAnchor.getContractNo()) ? receivedAnchor.getContractNo() : null,
                FACT_TYPE_EXPECT)
            .stream()
            .map(PerformanceFactSummaryDTO::getAmount)
            .filter(java.util.Objects::nonNull)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 0 值过滤（纯函数，供单测）：仅保留 amount &lt;&gt; 0 的事实（BigDecimal compareTo 比较）。
     */
    public static List<PerformanceFactSummaryDTO> filterNonZero(List<PerformanceFactSummaryDTO> facts) {
        if (facts == null || facts.isEmpty()) {
            return new ArrayList<>();
        }
        List<PerformanceFactSummaryDTO> result = new ArrayList<>(facts.size());
        for (PerformanceFactSummaryDTO fact : facts) {
            if (fact.getAmount() != null && fact.getAmount().compareTo(BigDecimal.ZERO) != 0) {
                result.add(fact);
            }
        }
        return result;
    }

    // ==================== 提交 / 审批（workflow） ====================

    /**
     * 提交审批（§3.1）：新建单（SUBMITTED 且无流程实例）→ 启动 commission_apply 流程。
     * <p>
     * 发起人路由：申请人节点办理后进入总监节点；若发起人=总监（或超管），
     * 系统自动办理总监节点（含 §3.5 差异对齐判定），无差异时继续自动过财务直至完成。
     */
    @Transactional(rollbackFor = Exception.class)
    public void submit(Long applicationId, Long operatorId) {
        // 用干净实体（selectById）而非 getApplication：后者按实时口径覆盖 expectedAmount 供前端展示，
        // 若拿覆盖后的实体 updateById 会把展示值污染进提交快照（2026-10-11 修复）
        submit(applicationMapper.selectById(applicationId), operatorId);
    }

    /**
     * 提交审批（实体入参重载）：调用方持有的申请单实体（批量上下文/新建单）直接提交，
     * 避免为校验状态再回表一次。实体必须是未经过 {@link #getApplication} 展示覆盖的干净数据。
     */
    @Transactional(rollbackFor = Exception.class)
    public void submit(CommissionApplication application, Long operatorId) {
        submit(application, operatorId, false);
    }

    /**
     * 提交审批（实体入参重载 + 系统自动发起标记）。
     * <p>
     * 系统自动发起（实收自动审批通过触发）时：流程首节点以 operatorId 身份办理
     * （后台线程无登录上下文），且不执行「发起人=总监自动过总监节点」逻辑。
     */
    @Transactional(rollbackFor = Exception.class)
    public void submit(CommissionApplication application, Long operatorId, boolean systemInitiated) {
        submit(application, operatorId, systemInitiated, systemInitiated);
    }

    /**
     * 提交审批（实体入参重载 + 系统自动发起标记解耦）。
     * <p>
     * {@code systemInitiated} 只控制流程侧行为（显式指定发起人、跳过总监发起自动过节点）；
     * {@code markAutoInitiated} 单独控制 {@code auto_initiated} 标记。二者解耦后，
     * 「新签调整回退后的自动重提」可在无登录上下文下复用系统发起流程，
     * 又不会把人工发起的单误标为自动单（批次撤销会按该标记硬删单据）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void submit(CommissionApplication application, Long operatorId, boolean systemInitiated,
                       boolean markAutoInitiated) {
        if (application == null) {
            throw new ServiceException("结佣申请单不存在");
        }
        // 唯一可提交的单：新建单（已落 SUBMITTED 但尚未启动流程，建单即提交，无草稿态）。
        // 驳回/作废均为终态（2026-11-01）：单据结束、明细已冲销释放事实，重新发起走新建单，绝不重提旧单。
        if (application.getStatus() != ApplicationStatus.SUBMITTED
            || StringUtils.isNotBlank(application.getProcessInstanceId())) {
            throw new ServiceException("仅新建单可提交（当前：" + application.getStatus().getDesc()
                + "）；已驳回/已作废单请重新发起结佣");
        }

        // ===== 第一阶段：流程侧操作（先于 application 改状态）=====
        // 顺序：先跑流程，再改 application.status。原因：
        //
        // 测试环境实锤（2026-10-25 18:10~18:18）：同一分钟同一段批量触发代码，
        // 部分单变成 SUBMITTED，部分变成「无流程的单据 + 有 processInstanceId」。根因推测是
        // Warm-Flow + LiteFlow + dynamic-datasource 某处事务边界被割裂——流程侧的 save 先提交了，
        // 但 application 的 update 被回滚了。
        //
        // 重排顺序后，无论事务边界在哪个方向割裂，都不会留下「单据未提交 + 流程已存在」的脏数据：
        //   1. startWorkflow 抛异常 → 直接 throw，application 还没改，不会脏
        //   2. startWorkflow 成功了但后续 application update 抛异常 → catch 里 cancel 已创建
        //      的流程实例，保证流程侧也被清理
        boolean workflowCreated = false;
        String workflowIdBefore = application.getProcessInstanceId();
        try {
            // 新建单 → 启动流程（系统自动发起无登录上下文，显式指定办理人，避免发起人变量为空）
            startWorkflow(application, systemInitiated ? operatorId : null);
            workflowCreated = true;

            // ===== 第二阶段：application 侧改状态 =====
            // 系统自动发起标记：供导入批次撤销时精确识别「导入连锁产生」的结佣单
            if (markAutoInitiated) {
                application.setAutoInitiated(Boolean.TRUE);
            }
            application.setStatus(ApplicationStatus.SUBMITTED);
            int updated = applicationMapper.updateById(application);
            // @Version 乐观锁：并发场景下可能被 revertAndResubmitIfNeeded 先 updateById 抢走版本号
            // 此时 WHERE id=? AND version=? 匹配不到 → 影响行数=0 → 必须显式抛出异常让事务回滚
            // （第一阶段 startWorkflow 已在同事务里 INSERT 的 flow_instance 也一起回滚），
            // 否则会静默退出留下「单据未提交 + 有 flow_instance」的脏数据
            if (updated == 0) {
                // 乐观锁冲突是典型的「临时错误」：并发下 revertAndResubmitIfNeeded 抢走了版本号。
                // 必须抛 RuntimeException（而非 ServiceException），让上层调用方：
                //   · 批量发起 apply() catch ServiceException 时不会误伤 → 这张单被计入"失败"而非"跳过"
                //   · Outbox Dispatcher 捕获后会走指数退避重试（30s→60s→120s... 最多 10 次）
                //     并发窗口过后重试即可成功，不会永远卡死
                throw new RuntimeException("申请单已被并发修改（version 不匹配），重试即可成功。contractNo="
                    + application.getContractNo() + ", applyNo=" + application.getApplyNo()
                    + ", version=" + application.getVersion());
            }
            // 明细随单流转：建单时明细为 DRAFT，提交即推进为 PENDING（与申请单提交同一事务）
            itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
                .eq(CommissionItem::getApplicationId, application.getId())
                .eq(CommissionItem::getStatus, ItemStatus.DRAFT)
                .set(CommissionItem::getStatus, ItemStatus.PENDING));

            // 发起人=总监（或超管）→ 以登录人身份办理总监节点（§3.1 总监发起）；
            // 系统自动发起不适用（后台无登录上下文，总监节点保留人工审批）
            if (!systemInitiated && currentRoles().contains(ROLE_DIRECTOR)) {
                Long directorTask = taskAtNode(application.getId(), NODE_DIRECTOR);
                if (directorTask == null) {
                    throw new ServiceException("总监发起后未停留在总监审批节点，请联系管理员");
                }
                completeTaskAsLoginUser(application.getId(), ApprovalAction.PASS, "总监发起，系统自动审批");
            }
            refreshCurrentNode(application);
        } catch (Exception e) {
            // 如果第一阶段新建了流程，但 application 侧后续操作抛异常，
            // 手动 cancel 已创建的流程实例，避免留下「单据未提交 + 流程已存在」的脏数据
            if (workflowCreated && StringUtils.isNotBlank(application.getProcessInstanceId())
                && !application.getProcessInstanceId().equals(workflowIdBefore)) {
                try {
                    approvalPort.cancel(BizType.COMMISSION, application.getId());
                    log.warn("[结佣-提交] application 侧操作抛异常，已清理已创建的流程：applyNo={}, reason={}",
                        application.getApplyNo(), e.getMessage());
                } catch (Exception cancelEx) {
                    log.error("[结佣-提交] 清理流程实例也失败！！可能残留「单据未提交 + 流程脏数据」：applyNo={}, cleanupReason={}, originalReason={}",
                        application.getApplyNo(), cancelEx.getMessage(), e.getMessage());
                }
            }
            throw e;
        }
        log.info("[结佣-提交] 合同申请单已提交：applyNo={}, contractNo={}, operator={}, node={}",
            application.getApplyNo(), application.getContractNo(), operatorId, application.getCurrentNode());
    }

    /**
     * 单个审批通过（§3.3，供 Excel 批量审批复用）：办理当前待办任务，节点鉴权完全交给流程引擎。
     * <p>
     * 引擎按 flow_user 名单判权（越权直接拒绝）；总监节点办理后的 §3.5 实收对齐与
     * 「无差异自动过财务」由 {@code CommissionApplyWorkflowListener} 的 capp_finance
     * 任务创建事件接管，无论总监从「我的待办」还是业务页通过都会触发。
     * </p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void approve(Long applicationId, ApprovalAction action, String comment) {
        CommissionApplication application = requireSubmitted(applicationId);
        String node = approvalPort.currentNodeCode(BizType.COMMISSION, applicationId);
        if (!NODE_DIRECTOR.equals(node) && !NODE_FINANCE.equals(node)) {
            throw new ServiceException("当前无可审批节点（节点=" + node + "）");
        }
        Long taskId = approvalPort.currentTaskId(BizType.COMMISSION, applicationId);
        if (taskId == null) {
            throw new ServiceException("当前无待办任务");
        }
        // T-04：总监 PASS 前更新流程变量 realAmount/expectedAmount 为最新值，
        // 互斥网关按 eq@@${realAmount}@@${expectedAmount} 求值决定是否跳过财务。
        // REJECT 不触发互斥网关，无需更新金额变量。
        if (NODE_DIRECTOR.equals(node) && action == ApprovalAction.PASS) {
            updateAmountVariables(application);
        }
        String defaultComment = action == ApprovalAction.PASS
            ? (NODE_DIRECTOR.equals(node) ? "总监审批通过" : "财务审批通过")
            : (NODE_DIRECTOR.equals(node) ? "总监审批驳回" : "财务审批驳回");
        String message = StringUtils.isBlank(comment) ? defaultComment : comment;
        completeTaskAsLoginUser(applicationId, action, message);
        refreshCurrentNode(application);
    }

    /**
     * 便捷方法：默认 PASS 通过，无意见。
     * <p>批量审批 / 内部自动审批场景使用，保持向后兼容。
     */
    @Transactional(rollbackFor = Exception.class)
    public void approve(Long applicationId) {
        approve(applicationId, ApprovalAction.PASS, null);
    }

    /**
     * 更新流程变量 realAmount / expectedAmount（供互斥网关 skip_condition 求值，T-04）。
     * <p>结佣金额=新签口径，realAmount 与 expectedAmount 同基数天然一致；
     * 是否跳过财务节点由 {@code panjia.commission.skip_finance_when_match} 开关决定：
     * 开关开则令网关 eq 命中跳过财务，关则故意写不等值走财务人工审批。</p>
     */
    private void updateAmountVariables(CommissionApplication application) {
        BigDecimal expectedAmount = application.getExpectedAmount() == null
            ? BigDecimal.ZERO : application.getExpectedAmount();
        boolean skipEnabled = Boolean.TRUE.equals(
            configService.getConfigBool(CONFIG_SKIP_FINANCE_WHEN_MATCH));
        BigDecimal realAmount = skipEnabled
            ? expectedAmount : expectedAmount.add(BigDecimal.ONE);
        Map<String, Object> vars = new HashMap<>(2);
        vars.put("realAmount", realAmount);
        vars.put("expectedAmount", expectedAmount);
        approvalPort.setVariable(BizType.COMMISSION, application.getId(), vars);
    }

    /**
     * 以当前登录人身份办理任务（不忽略权限）。
     * <p>越权时流程引擎抛 {@code NULL_ROLE_NODE}（"无法跳转到该节点,请检查当前用户是否有权限!"），
     * 此处转为业务可读提示；其余异常原样抛出，避免掩盖真实故障。</p>
     */
    private void completeTaskAsLoginUser(Long applicationId, ApprovalAction action, String message) {
        // 平台约定：超管等同系统身份（原生 TaskOpPrepareComponent 亦对超管置 ignore），
        // 保留其运维解卡能力；除此之外的所有业务角色一律走引擎原生鉴权。
        if (LoginHelper.isSuperAdmin()) {
            approvalPort.completeAsSys(BizType.COMMISSION, applicationId, action, message);
            return;
        }
        try {
            approvalPort.complete(BizType.COMMISSION, applicationId, action, message);
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("请检查当前用户是否有权限") || msg.contains("无法跳转到该节点")) {
                throw new ServiceException("您不是该单据当前审批节点的办理人，无权审批", e);
            }
            throw e;
        }
    }

    /**
     * 按合同号批量审批（CompletableFuture 挂起等待，线程池逐单办理当前待办节点）。
     * <p>去重输入键，非 SUBMITTED 或无待办任务的跳过。单合同/订单失败不阻断整批。
     * 输入合同号→展开该合同下全部订单的申请单；输入订单号→仅审该订单；混录按申请单 ID 去重。
     * 异步线程用 completeTaskAsLoginUser 走引擎原生鉴权。
     *
     * @param period      结算月
     * @param contractNos 合同号/订单号列表（允许重复，内部去重）
     * @param operatorId  操作人 ID（异步线程无 Sa-Token 上下文，同步阶段捕获）
     * @return 批量审批结果
     */
    public CompletableFuture<CommissionBatchResultVo> batchApproveByContract(
            String period, List<String> contractNos, Long operatorId) {
        if (StringUtils.isBlank(period)) {
            throw new ServiceException("结算月不能为空");
        }
        if (contractNos == null || contractNos.isEmpty()) {
            throw new ServiceException("合同号列表不能为空");
        }
        LinkedHashSet<String> deduped = new LinkedHashSet<>();
        for (String c : contractNos) {
            if (c != null && !c.trim().isEmpty()) {
                deduped.add(c.trim());
            }
        }
        if (deduped.isEmpty()) {
            throw new ServiceException("合同号列表不能为空");
        }
        // 同步阶段过滤：在 HTTP 线程中有 Sa-Token 上下文。
        // ① 一条 IN 查询取所有 SUBMITTED 申请单（替代逐单 selectOne 的 N 次查询）；
        // ② myCurrentTasks 以 3 条 SQL 完成全部单据的待办鉴权（替代逐单 isMyTask 的 3N 条 SQL）。
        // 键口径与批量发起一致（2026-10-12）：输入合同号→展开该合同下全部订单的申请单逐张审；
        // 输入订单号→只审该订单；同批混录按申请单 ID 去重，避免同一单办两次。
        CommissionBatchResultVo syncResult = new CommissionBatchResultVo();
        List<CommissionApplication> submittedApps = loadSubmittedApplicationsBatch(period, deduped);
        Map<String, List<CommissionApplication>> appsByContract = new HashMap<>();
        Map<String, CommissionApplication> appsByOrder = new HashMap<>();
        for (CommissionApplication app : submittedApps) {
            if (StringUtils.isNotBlank(app.getContractNo())) {
                appsByContract.computeIfAbsent(app.getContractNo(), k -> new ArrayList<>()).add(app);
            }
            if (StringUtils.isNotBlank(app.getOrderNo())) {
                appsByOrder.putIfAbsent(app.getOrderNo(), app);
            }
        }
        // 输入键 → 目标申请单（按 ID 去重保序：同合同各单仅审一次，混录合同号+订单号不重复）
        LinkedHashMap<Long, CommissionApplication> targetApps = new LinkedHashMap<>();
        int noAppKeyCount = 0;
        for (String key : deduped) {
            // 输入是订单号（存在 order_no=输入键的申请单）→ 只审该单；否则按合同号展开全部订单单
            CommissionApplication orderApp = appsByOrder.get(key);
            List<CommissionApplication> targets = orderApp != null
                ? List.of(orderApp)
                : appsByContract.getOrDefault(key, Collections.emptyList());
            if (targets.isEmpty()) {
                // 该合同/订单期间无 SUBMITTED 申请单：按输入键计入跳过
                syncResult.getSkippedContracts().add(key);
                noAppKeyCount++;
                continue;
            }
            for (CommissionApplication app : targets) {
                targetApps.putIfAbsent(app.getId(), app);
            }
        }
        Map<Long, MyTaskBrief> myTaskMap = targetApps.isEmpty()
            ? Map.of()
            : approvalPort.myCurrentTasks(BizType.COMMISSION, new ArrayList<>(targetApps.keySet()));
        // 逐单鉴权：有当前用户可办任务才入异步办理；结果清单用申请单订单号（空则合同号）展示
        List<BatchApproveItem> approveItems = new ArrayList<>(targetApps.size());
        for (CommissionApplication application : targetApps.values()) {
            String displayKey = StringUtils.isNotBlank(application.getOrderNo())
                ? application.getOrderNo() : application.getContractNo();
            MyTaskBrief task = myTaskMap.get(application.getId());
            if (task == null) {
                syncResult.getSkippedContracts().add(displayKey);
                continue;
            }
            approveItems.add(new BatchApproveItem(displayKey, application, task));
        }
        // total = 展开后的申请单数（无待办任务的已计入跳过）+ 无申请单的输入键数
        syncResult.setTotal(targetApps.size() + noAppKeyCount);
        syncResult.setSkipped(syncResult.getSkippedContracts().size());
        syncResult.setFailed(syncResult.getFailedContracts().size());
        log.info("[结佣-批量审批] period={}, 输入={}, 展开申请单={}, myTasks={}, skipped={}, operator={}",
            period, deduped.size(), targetApps.size(), approveItems.size(),
            syncResult.getSkipped(), operatorId);
        final CommissionBatchResultVo preResult = syncResult;
        return CompletableFuture.supplyAsync(
            () -> {
                CommissionBatchResultVo asyncResult = doBatchApprove(period, approveItems);
                preResult.getSkippedContracts().forEach(asyncResult.getSkippedContracts()::add);
                preResult.getFailedContracts().forEach(asyncResult.getFailedContracts()::add);
                asyncResult.setTotal(preResult.getTotal());
                asyncResult.setSkipped(asyncResult.getSkippedContracts().size());
                asyncResult.setFailed(asyncResult.getFailedContracts().size());
                return asyncResult;
            }, taskExecutor);
    }

    /** IN 键分片大小：键集随业务量可达数千上万，整包 IN 会撑爆 SQL 文本（parse 开销/内存），分片查询后内存合并 */
    private static final int IN_KEYS_CHUNK = 500;

    /** 键集合分片（去重保序）。 */
    private static List<List<String>> chunkKeys(Collection<String> keys) {
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(keys));
        List<List<String>> chunks = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i += IN_KEYS_CHUNK) {
            chunks.add(distinct.subList(i, Math.min(i + IN_KEYS_CHUNK, distinct.size())));
        }
        return chunks;
    }

    /**
     * 按业务键集合取逐期实收（有效明细口径，正负不抵消），按业务键归组、期间升序。
     * <p>SQL 是「订单号 IN 分片 OR 合同号 IN 分片」双列命中：同一笔实收明细的订单号与合同号
     * 可能落在不同分片，跨分片被重复返回，累加后实收金额成倍放大（2026-11-05 生产问题：
     * 不选条件多分片查询时单合同实收被放大，按合同查询仅单分片时正常）。
     * 这里要求「结果业务键属于本分片」才接受，保证每个业务键只由一个分片返回一次。
     */
    private Map<String, List<PerformanceContractSummaryDTO>> loadReceivedPeriodStats(Collection<String> bizKeys,
                                                                                   Long employeeId, Collection<Long> deptIds) {
        Map<String, List<PerformanceContractSummaryDTO>> statsByKey = new HashMap<>();
        if (bizKeys == null || bizKeys.isEmpty()) {
            return statsByKey;
        }
        for (List<String> chunk : chunkKeys(bizKeys)) {
            Set<String> chunkSet = new HashSet<>(chunk);
            for (PerformanceContractSummaryDTO pc
                : performanceQueryPort.listDirectionalPeriodSummaries(chunk, FACT_TYPE_REAL, employeeId, deptIds)) {
                if (StringUtils.isBlank(pc.getBizKey()) || !chunkSet.contains(pc.getBizKey())) {
                    continue;
                }
                statsByKey.computeIfAbsent(pc.getBizKey(), k -> new ArrayList<>()).add(pc);
            }
        }
        for (List<PerformanceContractSummaryDTO> list : statsByKey.values()) {
            list.sort(Comparator.comparing(pc -> StringUtils.trimToEmpty(pc.getPeriod())));
        }
        return statsByKey;
    }

    /**
     * 分片 IN 查询批量取指定合同/订单当月全部 SUBMITTED 申请单（批量审批预检用）。
     * <p>双列 OR 命中：合同号输入会带回该合同下全部订单的申请单，由调用方按订单/合同分组展开；
     * 同合同多订单各一张单，不再只取最新一张（2026-10-12）。
     */
    private List<CommissionApplication> loadSubmittedApplicationsBatch(
            String period, Collection<String> contractNos) {
        if (contractNos.isEmpty()) {
            return List.of();
        }
        List<CommissionApplication> apps = new ArrayList<>();
        for (List<String> chunk : chunkKeys(contractNos)) {
            apps.addAll(applicationMapper.selectList(
                new LambdaQueryWrapper<CommissionApplication>()
                    .eq(CommissionApplication::getPeriod, period)
                    .and(w -> w.in(CommissionApplication::getContractNo, chunk)
                        .or().in(CommissionApplication::getOrderNo, chunk))
                    .eq(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED)));
        }
        return apps;
    }

    /**
     * 逐单审批（线程池执行，CompletableFuture 供应方）。
     * 申请单与当前待办（taskId/nodeCode）均由同步阶段预检透传，异步不再查申请单/当前任务；
     * 用 completeTaskAsSys 按 taskId 办理（ignore=true），权限已在预检阶段闭合。
     * 预检后任务若被他人抢先办理，引擎抛异常计入失败（并发安全）。
     */
    /**
     * 逐单审批（线程池执行）。
     * <p>
     * 多线程分片：合同之间无交集，按 50 个一组分片并行办理。
     */
    private CommissionBatchResultVo doBatchApprove(String period, List<BatchApproveItem> items) {
        CommissionBatchResultVo result = new CommissionBatchResultVo();
        result.setTotal(items.size());
        if (items.isEmpty()) {
            return result;
        }
        // 按 50 个一组分片并行
        int chunkSize = 50;
        List<List<BatchApproveItem>> chunks = new ArrayList<>();
        for (int i = 0; i < items.size(); i += chunkSize) {
            chunks.add(items.subList(i, Math.min(i + chunkSize, items.size())));
        }
        List<CompletableFuture<CommissionBatchResultVo>> futures = chunks.stream()
            .map(chunk -> CompletableFuture.supplyAsync(
                () -> doBatchApproveChunk(chunk), taskExecutor))
            .toList();
        for (CompletableFuture<CommissionBatchResultVo> f : futures) {
            try {
                CommissionBatchResultVo chunkResult = f.join();
                result.getSuccessContracts().addAll(chunkResult.getSuccessContracts());
                result.getSkippedContracts().addAll(chunkResult.getSkippedContracts());
                result.getFailedContracts().addAll(chunkResult.getFailedContracts());
            } catch (Exception e) {
                log.error("[结佣-批量审批] 分片处理异常", e);
            }
        }
        result.setSuccess(result.getSuccessContracts().size());
        result.setSkipped(result.getSkippedContracts().size());
        result.setFailed(result.getFailedContracts().size());
        log.info("[结佣-批量审批] period={}, 分片={}, 成功={}, 跳过={}, 失败={}",
            period, chunks.size(), result.getSuccess(), result.getSkipped(), result.getFailed());
        return result;
    }

    /** 单分片审批 */
    private CommissionBatchResultVo doBatchApproveChunk(List<BatchApproveItem> items) {
        CommissionBatchResultVo result = new CommissionBatchResultVo();
        for (BatchApproveItem item : items) {
            String contractNo = item.contractNo;
            try {
                String node = item.task.getNodeCode();
                if (!NODE_DIRECTOR.equals(node) && !NODE_FINANCE.equals(node)) {
                    result.getSkippedContracts().add(contractNo);
                    continue;
                }
                if (NODE_DIRECTOR.equals(node)) {
                    updateAmountVariables(item.application);
                }
                String defaultComment = NODE_DIRECTOR.equals(node) ? "总监审批通过" : "财务审批通过";
                approvalPort.completeTaskAsSys(item.task.getTaskId(), "批量审批：" + defaultComment);
                refreshCurrentNode(item.application);
                result.getSuccessContracts().add(contractNo);
            } catch (Exception e) {
                result.getFailedContracts().add(contractNo);
                log.warn("[结佣-批量审批] 合同 {} 审批失败：{}", contractNo, e.getMessage());
            }
        }
        return result;
    }

    /**
     * 作废申请单：SUBMITTED/REJECTED/LOCKED 可作废；
     * 超管可作废任意单据，其他用户仅可作废本人发起的单据（服务端兜底防越权）。
     * <p>
     * - 未锁定单（SUBMITTED/REJECTED）：冲销未审批明细（DRAFT/PENDING），释放事实；
     * - 已锁定单（LOCKED）：冲销全部明细（含 APPROVED），释放事实，薪资域 findLocked 仅取 APPROVED，
     *   作废后该单不再计入工资；后续可重新发起，按发起日重新生成当月结佣记录。
     * 运行中的流程先终止（cancel 事件回调冲销明细）；REJECTED/LOCKED 单据的流程已结束，
     * deleteInstanceSys 走标准删除链清理实例记录。
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long applicationId, Long operatorId) {
        CommissionApplication application = getApplication(applicationId);
        if (!LoginHelper.isSuperAdmin()
            && !Objects.equals(application.getApplicantId(), operatorId)) {
            throw new ServiceException("仅可作废本人发起的申请单");
        }
        if (application.getStatus() != ApplicationStatus.SUBMITTED
            && application.getStatus() != ApplicationStatus.REJECTED
            && application.getStatus() != ApplicationStatus.LOCKED) {
            throw new ServiceException("仅审批中/已驳回/已锁定状态可作废（当前：" + application.getStatus().getDesc() + "）");
        }
        // 封账后不可作废（含已锁定单）：封账期间结佣数据已固化，作废会导致已发工资追溯，必须先解封
        checkPeriodOpen(application.getPeriod(), "作废结佣");
        if (StringUtils.isNotBlank(application.getProcessInstanceId())) {
            // 终止运行中的流程实例（触发 cancel 事件，监听器置 CANCELLED + 冲销明细，幂等）
            approvalPort.cancel(BizType.COMMISSION, applicationId);
        }
        // 无流程实例的单（历史迁移来的新建单）：本地直接置 CANCELLED 并冲销明细；
        // 已锁定单：冲销全部明细（含 APPROVED），释放事实供重新发起
        reverseAllItems(applicationId);
        // 明细 UPDATE 会清空 MyBatis 一级缓存并推进数据版本，这里重新加载避免乐观锁更新丢失
        application = applicationMapper.selectById(applicationId);
        if (application != null && application.getStatus() != ApplicationStatus.CANCELLED) {
            application.setItemCount(0);
            application.setTotalAmount(BigDecimal.ZERO);
            application.setStatus(ApplicationStatus.CANCELLED);
            application.setCurrentNode(null);
            applicationMapper.updateById(application);
        }
        log.info("[结佣-作废] applyNo={}, fromStatus={}, operator={}",
            application == null ? applicationId : application.getApplyNo(),
            application == null ? "?" : application.getStatus(), operatorId);
    }

    // ==================== 工作流回调 ====================

    /**
     * commission_apply 流程事件处理（CommissionApplyWorkflowListener 调用）。
     * <ul>
     *   <li>finish：SUBMITTED → LOCKED，落 approved_month=当前月，明细 PENDING→APPROVED，发结佣通过事件；</li>
     *   <li>back：→ REJECTED（终态，未审批明细冲销释放事实，用户重新发起新单）；</li>
     *   <li>cancel/invalid/termination：→ CANCELLED，未审批明细冲销释放事实。</li>
     * </ul>
     */
    @Transactional(rollbackFor = Exception.class)
    public void handleWorkflowEvent(Long applicationId, String status, String handler, String message) {
        CommissionApplication application = applicationMapper.selectById(applicationId);
        if (application == null) {
            log.warn("[结佣工作流] 申请单不存在，忽略：id={}, status={}", applicationId, status);
            return;
        }
        Long handlerId = parseHandlerId(handler);
        switch (status == null ? "" : status) {
            case "finish" -> {
                if (application.getStatus() == ApplicationStatus.LOCKED) {
                    return;
                }
                String approvedMonth = LocalDateTime.now().format(PERIOD_FORMATTER);
                List<CommissionItem> pendingItems = itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
                    .eq(CommissionItem::getApplicationId, applicationId)
                    .eq(CommissionItem::getStatus, ItemStatus.PENDING));
                itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
                    .eq(CommissionItem::getApplicationId, applicationId)
                    .eq(CommissionItem::getStatus, ItemStatus.PENDING)
                    .set(CommissionItem::getStatus, ItemStatus.APPROVED)
                    .set(CommissionItem::getApprovedMonth, approvedMonth));
                application.setStatus(ApplicationStatus.LOCKED);
                application.setCurrentNode(null);
                application.setApprovedMonth(approvedMonth);
                LocalDateTime approvedAt = LocalDateTime.now();
                if (handlerId != null) {
                    application.setApproverId(handlerId);
                }
                application.setApproveTime(approvedAt);
                application.setLockTime(approvedAt);
                applicationMapper.updateById(application);

                CommissionApprovedEvent event = new CommissionApprovedEvent();
                event.setApplicationId(applicationId);
                event.setPeriod(application.getPeriod());
                event.setApprovedMonth(approvedMonth);
                event.setDeptId(application.getDeptId());
                event.setItemIds(pendingItems.stream().map(i -> String.valueOf(i.getId())).toList());
                eventPort.emit(event);
                log.info("[结佣工作流] 审批通过已锁定：id={}, applyNo={}, approvedMonth={}, items={}",
                    applicationId, application.getApplyNo(), approvedMonth, pendingItems.size());
            }
            case "back" -> {
                if (application.getStatus() != ApplicationStatus.SUBMITTED) {
                    return;
                }
                // 驳回 = 终态（2026-11-01）：未审批明细随单冲销，释放新签事实，
                // 合同/订单立即回到「可发起」列表，业务人员直接重新发起新单，无需先作废
                reverseUnapprovedItems(applicationId, ReversedReason.APPLICATION_REJECTED);
                application.setStatus(ApplicationStatus.REJECTED);
                application.setItemCount(0);
                application.setTotalAmount(BigDecimal.ZERO);
                application.setCurrentNode(null);
                // 与实收审批单口径一致：驳回也留痕审批人/审批时间
                if (handlerId != null) {
                    application.setApproverId(handlerId);
                    application.setApproveTime(LocalDateTime.now());
                }
                applicationMapper.updateById(application);
                log.info("[结佣工作流] 驳回（终态，明细已冲销释放事实）：id={}, message={}", applicationId, message);
            }
            case "cancel", "invalid", "termination" -> {
                reverseUnapprovedItems(applicationId, ReversedReason.APPLICATION_CANCELLED);
                application.setItemCount(0);
                application.setTotalAmount(BigDecimal.ZERO);
                application.setStatus(ApplicationStatus.CANCELLED);
                application.setCurrentNode(null);
                applicationMapper.updateById(application);
                log.info("[结佣工作流] 作废/终止：id={}", applicationId);
            }
            default -> log.info("[结佣工作流] 忽略状态：id={}, status={}", applicationId, status);
        }
    }

    // ==================== 查询 ====================

    public PageResult<CommissionApplication> listApplications(CommissionApplyBo query, PageQuery pageQuery) {
        LambdaQueryWrapper<CommissionApplication> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), CommissionApplication::getPeriod, query.getPeriod())
            .eq(StringUtils.isNotBlank(query.getStatus()), CommissionApplication::getStatus,
                ApplicationStatus.fromCode(query.getStatus()))
            .and(StringUtils.isNotBlank(query.getKeyword()), w -> w
                .like(CommissionApplication::getContractNo, query.getKeyword())
                .or().like(CommissionApplication::getOrderNo, query.getKeyword())
                .or().like(CommissionApplication::getPropertyAddress, query.getKeyword()));
        // 部门数据权限：按角色数据权限；未选门店=范围内全部门店合并，选了门店=该门店及下级
        List<Long> effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(query.getDeptId(), deptService::selectDeptAndChildById, "结佣");
        if (effectiveDeptIds != null) {
            if (effectiveDeptIds.isEmpty()) {
                wrapper.eq(CommissionApplication::getId, -1L);
            } else {
                wrapper.in(CommissionApplication::getDeptId, effectiveDeptIds);
            }
        }
        wrapper.orderByDesc(CommissionApplication::getCreateTime);
        var page = applicationMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(page.getRecords(), page.getTotal());
    }

    /** 有结佣申请单的期间（YYYY-MM，倒序，排除只剩驳回/作废终态单据的期间），供前端默认选中期间 */
    public java.util.List<String> listPeriods() {
        return applicationMapper.selectDistinctPeriods(
            java.util.List.of(ApplicationStatus.REJECTED.getCode(), ApplicationStatus.CANCELLED.getCode()));
    }

    /**
     * 按「合同」维度分页查询结佣申请（与业绩明细页合同维度对齐）。
     */
    public PageResult<CommissionContractVo> listContracts(CommissionApplyBo query, PageQuery pageQuery) {
        // period 可空：仅录合同号等关键字不选期间时跨期查询（与业绩明细列表口径一致）
        String period = StringUtils.trimToNull(query.getPeriod());
        String keyword = StringUtils.trimToNull(query.getKeyword());
        String bizType = StringUtils.trimToNull(query.getBizType());
        String statusFilter = StringUtils.trimToNull(query.getStatus());
        // 全部条件为空时不查询（避免全表扫描）；任一条件非空即可查询
        if (period == null && keyword == null && bizType == null
            && statusFilter == null
            && query.getDeptId() == null && query.getEmployeeId() == null) {
            return PageResult.build(Collections.emptyList(), 0L);
        }

        // 部门数据权限：按角色数据权限；未选门店=范围内全部门店合并，选了门店=该门店及下级
        List<Long> effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(query.getDeptId(), deptService::selectDeptAndChildById, "结佣");

        // 合同汇总跨期查询（期间过滤在行侧按申请单期间做）：实收明细归属期间（rd.period）
        // 可与发起期间错位（如 6 月实收 10 月发起，申请单期间=2026-10），若按实收期间过滤
        // 会漏掉跨期发起的单据（发起成功但审批页按期间查不到，2026-10-11 修复）
        List<PerformanceContractSummaryDTO> contracts =
            performanceQueryPort.listContractSummaries(null, effectiveDeptIds, FACT_TYPE_REAL, query.getEmployeeId(), keyword);

        // 申请单只取候选合同/订单相关键（双列 OR 命中），分块查后按 id 倒序重排。
        // 旧实现对 pj_commission_application 全表 selectList（未选期间时把全部历史单据拉回内存），
        // 行绑定与期间/净额合并只会按候选行自身键取值，限定键集口径完全一致（2026-10-29 优化）
        Set<String> contractKeys = new HashSet<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            if (StringUtils.isNotBlank(c.getContractNo())) {
                contractKeys.add(c.getContractNo());
            }
            if (StringUtils.isNotBlank(c.getOrderNo())) {
                contractKeys.add(c.getOrderNo());
            }
        }
        // 注意：此处不能按所选期间过滤申请单 —— 实收按到账月切片归属需要同键完整单据链
        // （本单窗口上界 = 下一张同向单期间），只取选定期会在选定期提前吸收后续期间的实收；
        // 行级期间过滤在下方逐单处理
        List<CommissionApplication> applications = new ArrayList<>();
        for (List<String> chunk : chunkKeys(contractKeys)) {
            applications.addAll(applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
                .and(w -> w.in(CommissionApplication::getContractNo, chunk)
                    .or().in(CommissionApplication::getOrderNo, chunk))
                .orderByDesc(CommissionApplication::getId)));
        }
        // 分块查询会打散全局 id 倒序，合并后重排，保持「同键取最新单」的原有取值口径
        applications.sort(Comparator.comparing(CommissionApplication::getId).reversed());

        // 实收分期归属（2026-11-02 定稿，替代「锁定冻结」）：
        // 同一业务键的每笔有效实收按「到账月」归属到期间不晚于该月的最晚一张同向结佣单；
        // 晚于最后一张单的到账继续累计到该单（审批锁定不再冻结实收展示）。
        // 一次批量取全部键的逐期实收，避免逐单回表；分片结果按业务键归组（跨片重复已剔除）
        Map<String, List<PerformanceContractSummaryDTO>> receivedStatsByKey =
            loadReceivedPeriodStats(contractKeys, query.getEmployeeId(), effectiveDeptIds);
        // 补收识别（2026-11-03，7.6）：补收月从归属切片中剔除，补收金额不并入任何结佣单
        ReceivedSplit split = splitReceivedBySupplement(receivedStatsByKey, contractKeys);
        // 补收行展示需要合同快照（合同号/订单号/类型/房源/签约时间），按归一业务键取一份
        Map<String, PerformanceContractSummaryDTO> contractByBizKey = new HashMap<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            String k = summaryBizKey(c);
            if (k != null) {
                contractByBizKey.putIfAbsent(k, c);
            }
        }
        // 订单/合同 → 业务类型：用于按每个单据自身的归一业务键归属实收，
        // 尤其同合同下「二手合同衍生金融单」跨业务类型共享合同号时，避免把金融单的窗口
        // 算到二手行上（或反之）
        Map<String, String> bizTypeByOrderNo = new HashMap<>();
        Map<String, String> bizTypeByContractNo = new HashMap<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            if (StringUtils.isBlank(c.getBizType())) {
                continue;
            }
            if (StringUtils.isNotBlank(c.getOrderNo())) {
                bizTypeByOrderNo.putIfAbsent(c.getOrderNo(), c.getBizType());
            }
            if (StringUtils.isNotBlank(c.getContractNo())) {
                bizTypeByContractNo.putIfAbsent(c.getContractNo(), c.getBizType());
            }
        }

        // 单据按业务键分组（一个合同/订单可有多张单：按新签归属月拆单后，同一合同每月一张）。
        // 退单冲减单（TD 前缀）不优先，仅在该键下无正常单时兜底，保证「原单 + 退单冲减单」并存时
        // 合同行仍绑定原单不张冠李戴
        Map<String, List<CommissionApplication>> appsByKey = new LinkedHashMap<>();
        for (CommissionApplication app : applications) {
            if (StringUtils.isNotBlank(app.getContractNo())) {
                appsByKey.computeIfAbsent(app.getContractNo(), k -> new ArrayList<>()).add(app);
            }
            if (StringUtils.isNotBlank(app.getOrderNo())) {
                appsByKey.computeIfAbsent(app.getOrderNo(), k -> new ArrayList<>()).add(app);
            }
        }
        // 每键下单：期间升序（7 月在前、8 月在后），同期内正常单在前、退单冲减单在后
        for (List<CommissionApplication> list : appsByKey.values()) {
            list.sort(Comparator.comparing((CommissionApplication a) -> StringUtils.trimToEmpty(a.getPeriod()))
                .thenComparing(a -> isRefundApply(a) ? 1 : 0)
                .thenComparing(a -> a.getId() == null ? 0L : a.getId()));
        }

        // 期间口径的合同汇总：按行期间（=单据归属月）各取一份「仅当期」汇总，用于行上的新签/实收金额。
        // 主汇总跨期取数，退单月会把正负流水抵消成 0；拆单后每条行都按自身期间取数，
        // 7 月签约行与 8 月退单行各自显示当期的正/负金额（用户 2026-10-23 反馈的诉求仍满足）
        Map<String, Map<String, PerformanceContractSummaryDTO>> periodSummaryMap = new HashMap<>();
        for (String p : applications.stream()
            .map(CommissionApplication::getPeriod)
            .filter(StringUtils::isNotBlank)
            // 选定期查询时只保留该期，避免逐期回表
            .filter(p -> StringUtils.isBlank(period) || period.equals(p))
            .collect(Collectors.toSet())) {
            Map<String, PerformanceContractSummaryDTO> byKey = new HashMap<>();
            for (PerformanceContractSummaryDTO pc : performanceQueryPort.listContractSummaries(
                p, effectiveDeptIds, FACT_TYPE_REAL, query.getEmployeeId(), keyword)) {
                if (StringUtils.isNotBlank(pc.getOrderNo())) {
                    byKey.putIfAbsent(pc.getOrderNo(), pc);
                }
                if (StringUtils.isNotBlank(pc.getContractNo())) {
                    byKey.putIfAbsent(pc.getContractNo(), pc);
                }
            }
            periodSummaryMap.put(p, byKey);
        }

        // bizType / keyword 已在方法开头提取，此处直接复用
        // 审批节点数据隔离：审批中单据仅本人角色对应节点可见（财务→FINANCE，总监→DIRECTOR），超管看全部
        boolean nodeScopeAll = LoginHelper.isSuperAdmin();
        Set<String> myNodes = nodeScopeAll ? Set.of() : currentApprovalNodes();

        // 折算因子：本轮合同共用一次批量查询（同一 bizType 同一因子），逐行经公共方法取值
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(
            contracts.stream().map(PerformanceContractSummaryDTO::getBizType).collect(Collectors.toSet()));

        // 退单三态筛选：合同级口径，已退单 = pj_perf_refund 存在 EXECUTED 记录（合同号/订单号双键命中）。
        // 批量预查已退单 bizKey 集合，循环内内存过滤，避免逐行回表
        String refundFilter = StringUtils.trimToNull(query.getRefundFilter());
        Set<String> refundedKeys = Collections.emptySet();
        if (refundFilter != null && !contracts.isEmpty()) {
            Set<String> refundBizKeys = new HashSet<>();
            for (PerformanceContractSummaryDTO c : contracts) {
                if (StringUtils.isNotBlank(c.getOrderNo())) {
                    refundBizKeys.add(c.getOrderNo());
                }
                if (StringUtils.isNotBlank(c.getContractNo())) {
                    refundBizKeys.add(c.getContractNo());
                }
            }
            refundedKeys = performanceQueryPort.findRefundedBizKeys(refundBizKeys);
        }

        // 按员工或门店筛选时：新签/结佣业绩均按「本单符合筛选条件的明细」口径展示。
        // 不用申请单合同全量快照（会把同合同其他业绩人/门店金额算进来），
        // 也不用跨期合计（会把后续期间退单负数提前抵扣到本期行，同合同多张单还会重复累计）
        Map<Long, BigDecimal> scopedItemAmountMap = new HashMap<>();
        Map<Long, Long> scopedItemCountMap = new HashMap<>();
        boolean noneDeptVisible = effectiveDeptIds != null && effectiveDeptIds.isEmpty();
        if (query.getEmployeeId() != null || effectiveDeptIds != null) {
            List<Long> appIds = applications.stream()
                .map(CommissionApplication::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
            for (int i = 0; i < appIds.size(); i += IN_KEYS_CHUNK) {
                List<Long> chunk = appIds.subList(i, Math.min(i + IN_KEYS_CHUNK, appIds.size()));
                for (CommissionItem item : itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
                    .select(CommissionItem::getApplicationId, CommissionItem::getAmount)
                    .in(CommissionItem::getApplicationId, chunk)
                    .eq(query.getEmployeeId() != null, CommissionItem::getEmployeeId, query.getEmployeeId())
                    .in(effectiveDeptIds != null && !noneDeptVisible, CommissionItem::getDeptId, effectiveDeptIds)
                    .eq(noneDeptVisible, CommissionItem::getId, -1L)
                    .ne(CommissionItem::getStatus, ItemStatus.REVERSED))) {
                    scopedItemCountMap.merge(item.getApplicationId(), 1L, Long::sum);
                    if (item.getAmount() != null) {
                        scopedItemAmountMap.merge(item.getApplicationId(), item.getAmount(), BigDecimal::add);
                    }
                }
            }
        }

        List<CommissionContractVo> all = new ArrayList<>(contracts.size());
        // 封账判定：行期间=申请单归属期间（跨期发起时≠实收期间），不同期间懒加载判定缓存
        Map<String, Boolean> closedCache = new HashMap<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            // 行→单据匹配：先按行自身订单号取该订单的全部单据，未命中再退合同号。
            // 拆单后一个合同/订单可有多张单（每月一张），逐张成行；同合同多订单各自有单时，
            // 合同号键下会混入其它订单的单据，按订单号优先取值（2026-10-12 修复）不张冠李戴
            List<CommissionApplication> rowApps = new ArrayList<>();
            if (StringUtils.isNotBlank(c.getOrderNo())) {
                List<CommissionApplication> byOrder = appsByKey.get(c.getOrderNo());
                if (byOrder != null) {
                    rowApps.addAll(byOrder);
                }
            }
            if (rowApps.isEmpty() && StringUtils.isNotBlank(c.getContractNo())) {
                List<CommissionApplication> byContract = appsByKey.get(c.getContractNo());
                if (byContract != null) {
                    // 同合同多订单：订单行只挂本订单单据或无订单号的历史合同级单据，
                    // 禁止把同合同其它订单的单据挂到本行（2026-11-22 合同 100016183366 案例）
                    for (CommissionApplication app : byContract) {
                        if (StringUtils.isBlank(c.getOrderNo())
                            || StringUtils.isBlank(app.getOrderNo())
                            || c.getOrderNo().equals(app.getOrderNo())) {
                            rowApps.add(app);
                        }
                    }
                }
            }
            // 实收审批通过后系统自动生成结佣草稿单，无申请单的合同不在结佣明细展示
            if (rowApps.isEmpty()) {
                continue;
            }
            // 实收按到账月切片归属（见 attributeReceivedByApp）：每张单只取自己窗口内的到账，
            // 同键多张同向单互不重叠；锁定单继续吸收后续到账
            String rowBizKey = summaryBizKey(c);
            List<CommissionApplication> attributionApps = appsByKey.getOrDefault(rowBizKey, rowApps);
            // 按每个单据自身的归一业务键收敛归属窗口：同合同跨业务类型（二手合同衍生金融单）时，
            // 合同键下会混入其它业务类型的单据，不能参与本业务键的实收到账归属
            List<CommissionApplication> sameKeyApps = new ArrayList<>(attributionApps.size());
            for (CommissionApplication app : attributionApps) {
                String appBizType = StringUtils.isNotBlank(app.getOrderNo())
                    ? bizTypeByOrderNo.get(app.getOrderNo())
                    : bizTypeByContractNo.get(app.getContractNo());
                if (rowBizKey.equals(normalizedBizKey(appBizType, app.getOrderNo(), app.getContractNo()))) {
                    sameKeyApps.add(app);
                }
            }
            if (!sameKeyApps.isEmpty()) {
                attributionApps = sameKeyApps;
            }
            Map<Long, BigDecimal[]> attributedReceived = attributeReceivedByApp(
                attributionApps, split.statsForAttribution().get(rowBizKey));
            // 同键存在活跃负向单时，负向实收归属负向单，正向行不展示净额，避免重复
            boolean hasNegativeApp = hasActiveNegativeApp(attributionApps);
            Set<Long> seenAppIds = new HashSet<>();
            for (CommissionApplication app : rowApps) {
                if (app.getStatus() == null || (app.getId() != null && !seenAppIds.add(app.getId()))) {
                    continue;
                }
                // 期间过滤：按申请单归属期间（发起人选择的结佣期间），而非实收明细期间
                if (period != null && !period.equals(app.getPeriod())) {
                    continue;
                }
                String status = app.getStatus().getCode();
                // 未显式筛选状态时隐藏终态单据：驳回/作废明细已冲销、事实已释放，
                // 同一合同/订单只应展示一条有效结佣记录；历史仍可通过状态筛选查看
                if (statusFilter == null && isTerminalStatus(status)) {
                    continue;
                }
                if (statusFilter != null && !statusFilter.equals(status)) {
                    continue;
                }
                // 退单筛选：仅退单=命中已退单 bizKey；仅正常=未命中
                if (refundFilter != null) {
                    boolean refunded = refundedKeys.contains(c.getOrderNo()) || refundedKeys.contains(c.getContractNo());
                    if ("REFUND".equals(refundFilter) != refunded) {
                        continue;
                    }
                }
                // 审批节点数据隔离：审批中（SUBMITTED）单据仅「本人角色对应节点」或「申请人本人」可见；
                // 财务→FINANCE、总监→DIRECTOR，店长/经纪人看不到他人审批中的单据但能看到自己发起的，超管看全部
                if (!nodeScopeAll && ApplicationStatus.SUBMITTED.getCode().equals(status)
                    && (!myNodes.contains(app.getCurrentNode())
                        && !Objects.equals(app.getApplicantId(), LoginHelper.getUserId()))) {
                    continue;
                }
                if (keyword != null && !containsKeyword(c, keyword)) {
                    continue;
                }
                if (bizType != null && !bizType.equals(c.getBizType())) {
                    continue;
                }
                // 行级期间/封账：行期间恒取申请单归属期间（跨期发起时≠实收明细期间），
                // 封账按行期间判定（懒加载缓存，每个期间只回表一次）
                String rowPeriod = app.getPeriod();
                boolean rowClosed = closedCache.computeIfAbsent(rowPeriod, p -> periodCloseQueryPort.isClosed(p));
                // 金额取「该行期间」的合同汇总（退单月单独一块，正负不与他月抵消）；无该期汇总时回退跨期汇总
                PerformanceContractSummaryDTO rowC = c;
                Map<String, PerformanceContractSummaryDTO> byKey = periodSummaryMap.get(rowPeriod);
                if (byKey != null) {
                    PerformanceContractSummaryDTO ps = StringUtils.isNotBlank(c.getOrderNo())
                        ? byKey.get(c.getOrderNo()) : null;
                    if (ps == null && StringUtils.isNotBlank(c.getContractNo())) {
                        ps = byKey.get(c.getContractNo());
                        // 同合同不同订单（如二手合同衍生金融单）不得跨单借用期间汇总：
                        // 否则行订单号会被替换成另一订单号，详情按「合同号+订单号」AND 查不到本单
                        // （2026-12-02 合同 100012457752：二手单 11408920 借到金融单 240923153127400604104 汇总）
                        if (ps != null && StringUtils.isNotBlank(app.getOrderNo())
                            && StringUtils.isNotBlank(ps.getOrderNo())
                            && !ps.getOrderNo().equals(app.getOrderNo())) {
                            ps = null;
                        }
                    }
                    if (ps != null) {
                        rowC = ps;
                    }
                }
                CommissionContractVo vo = toContractVO(rowPeriod, rowClosed, rowC, app, status,
                    conversionFactorPort.factorOf(factorMap, c.getBizType()));
                // 行按单据展示（期间字段=该单归属月，periods 留空：
                // 前端以 periods 非空判定「跨期合并行」并禁用勾选/审批操作）
                vo.setPeriods(null);
                // 实收金额取该单按到账月归属后的份额（正负向互不抵消）；
                // 原值为对应份额的链原值，与到账合计不同时标「原值 → 调整后值」
                BigDecimal[] receivedAttr = app.getId() == null ? null : attributedReceived.get(app.getId());
                BigDecimal mergedReceived = receivedAttr == null ? BigDecimal.ZERO : receivedAttr[0];
                BigDecimal mergedOriginal = receivedAttr == null ? BigDecimal.ZERO : receivedAttr[1];
                vo.setReceivedAmount(mergedReceived);
                // 无负向结佣单时，负向实收按同一到账归属规则挂到正向单上，仅用于展示正/负/净额；
                // receivedAmount 与审批校验口径不变
                if (!hasNegativeApp && receivedAttr != null
                    && (app.getTotalAmount() == null || app.getTotalAmount().signum() >= 0)) {
                    BigDecimal displayNegative = receivedAttr[2] == null ? BigDecimal.ZERO : receivedAttr[2];
                    vo.setReceivedPositiveAmount(mergedReceived);
                    vo.setReceivedNegativeAmount(displayNegative);
                    vo.setReceivedNetAmount(mergedReceived.add(displayNegative));
                }
                if (mergedOriginal.compareTo(mergedReceived) != 0) {
                    vo.setReceivedAmountAdjusted(true);
                    vo.setOriginalReceivedAmount(mergedOriginal);
                } else {
                    vo.setReceivedAmountAdjusted(false);
                    vo.setOriginalReceivedAmount(null);
                }
                // 按员工或门店筛选时：新签/结佣业绩同源为本单符合筛选条件的明细合计，逐行一致且汇总自然相等；
                // 单内调整/退单行保留各自正负值，不再被跨期汇总抵消
                if (query.getEmployeeId() != null || effectiveDeptIds != null) {
                    BigDecimal scopedAmt = app.getId() == null ? BigDecimal.ZERO
                        : scopedItemAmountMap.getOrDefault(app.getId(), BigDecimal.ZERO);
                    BigDecimal factor = conversionFactorPort.factorOf(factorMap, c.getBizType());
                    vo.setAmount(scopedAmt);
                    vo.setConvertedAmount(conversionFactorPort.convert(scopedAmt, factor));
                    vo.setExpectedAmount(scopedAmt);
                    vo.setExpectedConvertedAmount(conversionFactorPort.convert(scopedAmt, factor));
                    vo.setDetailCount(app.getId() == null ? 0L : scopedItemCountMap.getOrDefault(app.getId(), 0L));
                    // 员工/门店口径下不存在「合同值→筛选值」调整箭头
                    vo.setExpectedAdjusted(false);
                    vo.setOriginalExpectedAmount(null);
                    vo.setOriginalExpectedConvertedAmount(null);
                }
                all.add(vo);
            }
        }

        // 补收只读行（2026-11-03，7.6）：期间=到账月、实收=当月正向补收合计、新签=0；
        // 不参与审批/结佣、不占用新签事实，详情与结佣明细同步排除（见 CommissionItemMapper 窗口上界）
        for (Map.Entry<String, List<PerformanceContractSummaryDTO>> e : split.supplementStatsByKey().entrySet()) {
            PerformanceContractSummaryDTO c = contractByBizKey.get(e.getKey());
            if (c == null) {
                continue;
            }
            // 与单据行同一组筛选口径；状态筛选未显式指定补收时不展示补收行
            if (keyword != null && !containsKeyword(c, keyword)) {
                continue;
            }
            if (bizType != null && !bizType.equals(c.getBizType())) {
                continue;
            }
            if (statusFilter != null && !RECEIVED_ONLY_STATUS.equals(statusFilter)) {
                continue;
            }
            boolean refunded = refundedKeys.contains(c.getOrderNo()) || refundedKeys.contains(c.getContractNo());
            if (refundFilter != null && ("REFUND".equals(refundFilter) != refunded)) {
                continue;
            }
            for (PerformanceContractSummaryDTO stat : e.getValue()) {
                String p = StringUtils.trimToNull(stat.getPeriod());
                if (p == null || (period != null && !period.equals(p))) {
                    continue;
                }
                CommissionContractVo vo = new CommissionContractVo();
                vo.setPeriod(p);
                vo.setPeriodClosed(closedCache.computeIfAbsent(p, x -> periodCloseQueryPort.isClosed(x)));
                vo.setContractNo(c.getContractNo());
                vo.setOrderNo(c.getOrderNo());
                vo.setBizType(c.getBizType());
                vo.setPropertyAddress(c.getPropertyAddress());
                vo.setBusinessDate(c.getBusinessDate());
                vo.setEmployeeCount(c.getEmployeeCount());
                vo.setStatus(RECEIVED_ONLY_STATUS);
                vo.setAmount(BigDecimal.ZERO);
                vo.setConvertedAmount(BigDecimal.ZERO);
                vo.setExpectedAmount(BigDecimal.ZERO);
                vo.setExpectedConvertedAmount(BigDecimal.ZERO);
                vo.setDetailCount(0L);
                vo.setReceivedAmount(stat.getReceivedPositiveAmount());
                vo.setReceivedAmountAdjusted(false);
                vo.setPeriods(null);
                all.add(vo);
            }
        }

        // 三个业绩列表统一排序：签约/认购时间倒序 → 合同号(空取订单号)次序 → id 倒序兜底
        all.sort((a, b) -> {
            if (a.getBusinessDate() == null && b.getBusinessDate() == null) {
                return compareContractRow(a, b);
            }
            if (a.getBusinessDate() == null) {
                return 1;
            }
            if (b.getBusinessDate() == null) {
                return -1;
            }
            int byDate = b.getBusinessDate().compareTo(a.getBusinessDate());
            return byDate != 0 ? byDate : compareContractRow(a, b);
        });
        int total = all.size();
        int pageNum = pageQuery.getPageNum() != null ? pageQuery.getPageNum() : 1;
        int pageSize = pageQuery.getPageSize() != null ? pageQuery.getPageSize() : 20;
        int from = Math.min((pageNum - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);
        List<CommissionContractVo> pageRows = new ArrayList<>(all.subList(from, to));
        // 实收金额「原值 → 调整后值」与「新增角色人」标记按行期间分组回填：
        // 拆单后每条行只看自己归属月的链原值/加人事实，避免 7 月调整被标到 8 月行
        Map<String, List<CommissionContractVo>> rowsByPeriod = new LinkedHashMap<>();
        for (CommissionContractVo vo : pageRows) {
            rowsByPeriod.computeIfAbsent(vo.getPeriod(), k -> new ArrayList<>()).add(vo);
        }
        for (Map.Entry<String, List<CommissionContractVo>> e : rowsByPeriod.entrySet()) {
            fillAddMemberMark(e.getKey(), e.getValue());
        }

        // 跨页全局汇总（统计栏不随分页变化）：合同/明细条数/金额按过滤后全集内存聚合；
        // 涉及人数须跨合同去重（同一员工可能在多个合同），走实收事实 COUNT(DISTINCT 员工键)
        Set<String> summaryKeys = new HashSet<>();
        // 汇总条「合同数」按归一业务键去重（同一合同多张单/补收行不重复计数）
        Set<String> summaryBizKeys = new HashSet<>();
        long summaryDetailCount = 0L;
        BigDecimal summaryTotalAmount = BigDecimal.ZERO;
        BigDecimal summaryConvertedAmount = BigDecimal.ZERO;
        BigDecimal summaryExpectedAmount = BigDecimal.ZERO;
        BigDecimal summaryExpectedConvertedAmount = BigDecimal.ZERO;
        BigDecimal summaryReceivedAmount = BigDecimal.ZERO;
        for (CommissionContractVo vo : all) {
            if (StringUtils.isNotBlank(vo.getContractNo())) {
                summaryKeys.add(vo.getContractNo());
            }
            if (StringUtils.isNotBlank(vo.getOrderNo())) {
                summaryKeys.add(vo.getOrderNo());
            }
            String summaryBizKey = normalizedBizKey(vo.getBizType(), vo.getOrderNo(), vo.getContractNo());
            if (summaryBizKey != null) {
                summaryBizKeys.add(summaryBizKey);
            }
            summaryDetailCount += vo.getDetailCount();
            if (vo.getAmount() != null) {
                summaryTotalAmount = summaryTotalAmount.add(vo.getAmount());
            }
            if (vo.getConvertedAmount() != null) {
                summaryConvertedAmount = summaryConvertedAmount.add(vo.getConvertedAmount());
            }
            // 新签合计只统计有效单据（审批中/已通过/已锁定）：驳回、作废为终态，明细已冲销、
            // 单据不再产生结佣，其新签金额（合同/期间级汇总）若仍参与累加，会与同合同/同期间的
            // 重新发起单据重复计入（2026-11-02 修复）
            if (!isTerminalStatus(vo.getStatus())) {
                if (vo.getExpectedAmount() != null) {
                    summaryExpectedAmount = summaryExpectedAmount.add(vo.getExpectedAmount());
                }
                if (vo.getExpectedConvertedAmount() != null) {
                    summaryExpectedConvertedAmount = summaryExpectedConvertedAmount.add(vo.getExpectedConvertedAmount());
                }
            }
            // 行实收已按到账月切片归属（同键同向各单互不重叠），直接累加即可
            if (vo.getReceivedAmount() != null) {
                summaryReceivedAmount = summaryReceivedAmount.add(vo.getReceivedAmount());
            }
        }
        PageResult<CommissionContractVo> result = PageResult.build(pageRows, (long) total);
        Map<String, Object> summary = new HashMap<>();
        summary.put("contractCount", summaryBizKeys.isEmpty() ? total : summaryBizKeys.size());
        // 涉及人数跨期统计：行集按申请单期间过滤，实收明细期间与申请单期间可错位，
        // 按查询期间过滤会漏掉跨期发起单据的员工（传 null 跨期，键集已限定行集范围）
        summary.put("employeeCount", performanceQueryPort.countDistinctEmployeesByKeys(null, summaryKeys, FACT_TYPE_REAL));
        summary.put("detailCount", summaryDetailCount);
        summary.put("totalAmount", summaryTotalAmount);
        // 折算后合计：结佣业绩折算后（totalConvertedAmount）与新签业绩折算后（totalExpectedConvertedAmount），
        // 汇总条在原始合计旁并排展示（折算因子为查询期间生效因子）
        summary.put("totalConvertedAmount", summaryConvertedAmount);
        summary.put("totalExpectedAmount", summaryExpectedAmount);
        summary.put("totalExpectedConvertedAmount", summaryExpectedConvertedAmount);
        summary.put("totalReceivedAmount", summaryReceivedAmount);
        summary.put("totalReceivedNegativeAmount", all.stream()
            .map(r -> r.getReceivedNegativeAmount() != null ? r.getReceivedNegativeAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        // 实收净额合计：有正/负/净额的行取净额，其余取自身实收，避免重复累加
        summary.put("totalReceivedNetAmount", all.stream()
            .map(r -> r.getReceivedNetAmount() != null
                ? r.getReceivedNetAmount()
                : (r.getReceivedAmount() != null ? r.getReceivedAmount() : BigDecimal.ZERO))
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        result.setSummary(summary);
        return result;
    }

    /**
     * 结佣发起页：查可发起合同。
     * <p>
     * 主查询 = pj_perf_received_apply 状态审批通过（keyword/bizType/门店/员工下推 SQL，签约日期倒序）；
     * 排除 = 订单号（空退合同号）已出现在任一活跃结佣单（一个订单只结一次佣，跨期不再拆分发起）；
     * 结佣金额 = 先按订单号查新签应收合计，未命中再按合同号，仍未命中记 0
     * （与发起建单 expectedAmount 的退化口径一致）。
     */
    public PageResult<CommissionContractVo> listAvailableContracts(CommissionApplyBo query, PageQuery pageQuery) {
        String keyword = StringUtils.trimToNull(query.getKeyword());
        // 必须提供门店或关键字，避免全公司全表扫描
        if (keyword == null && query.getDeptId() == null && query.getEmployeeId() == null) {
            return PageResult.build(Collections.emptyList(), 0L);
        }

        // 部门数据权限
        List<Long> effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(query.getDeptId(), deptService::selectDeptAndChildById, "结佣");

        // 实收审批通过的审批单行（订单维度，一行=一张审批单；展示字段取审批单快照）
        String bizType = StringUtils.trimToNull(query.getBizType());
        List<PerformanceContractSummaryDTO> contracts =
            performanceQueryPort.listApprovedApplies(effectiveDeptIds, query.getEmployeeId(), keyword, bizType,
                query.getRefundFilter());

        // 发起候选按「事实级增量」判定（2026-10-24 定稿）：不再按合同/订单整体隐藏。
        // 贝壳导入退单红冲很常见（8 月收 9 月退、6 月收 7 月退 8 月又补一部分），若合同已有
        // 锁定单就整行隐藏，负向与补充业绩将永远无法发起结佣；改为只排除已被结佣明细绑定的事实。
        // 结佣业绩口径：该合同/订单**未结佣**的跨期新签净额（正负均可发起），实收仅做 §3.2 门控。

        Set<String> expectKeys = new HashSet<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            if (StringUtils.isNotBlank(c.getOrderNo())) {
                expectKeys.add(c.getOrderNo());
            }
            if (StringUtils.isNotBlank(c.getContractNo())) {
                expectKeys.add(c.getContractNo());
            }
        }
        // 可结佣净额：SQL 侧按业务键 + 新签归属期聚合、并排除已被结佣明细占用的事实。
        // 旧实现把全部新签事实行拉回内存、再按事实 ID 分块查 pj_commission_item 排除已结佣，
        // 事实行数可达万级且分块产生多次 IN 查询（2026-10-29 优化为单条聚合 SQL）。
        // 口径不变：订单键只计本订单、合同键计全合同；按员工筛选时只看该员工事实。
        // 按归属期分行（2026-10-30）：同一合同 7 月签约已结佣、8 月退单未结佣时只出 8 月一行，
        // 不再把跨期正负合并成一行（合并行会让已结佣部分重复出现在发起页）
        Map<String, Map<String, PerformanceContractSummaryDTO>> unsettledByKey = expectKeys.isEmpty()
            ? Collections.emptyMap()
            : loadUnsettledExpectGroups(expectKeys, query.getEmployeeId());

        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(
            contracts.stream().map(PerformanceContractSummaryDTO::getBizType).collect(Collectors.toSet()));

        // 同合同多期实收审批单：同一 key 的多张审批单只用于取展示字段快照，不再合并期间/金额，
        // 代表行取 first（SQL 按 business_date 倒序，即最新一期）
        Map<String, List<PerformanceContractSummaryDTO>> grouped = new LinkedHashMap<>();
        for (PerformanceContractSummaryDTO c : contracts) {
            String rowKey = StringUtils.isNotBlank(c.getOrderNo()) ? c.getOrderNo() : c.getContractNo();
            if (StringUtils.isBlank(rowKey)) {
                continue;
            }
            grouped.computeIfAbsent(rowKey, k -> new ArrayList<>()).add(c);
        }

        // 一次取全部候选键的逐期实收：发起页实收与结佣列表/详情共用同一口径（跨片重复已剔除）
        Map<String, List<PerformanceContractSummaryDTO>> receivedStatsByKey =
            loadReceivedPeriodStats(expectKeys, query.getEmployeeId(), effectiveDeptIds);
        // 补收月不并入待发起行的实收（与结佣列表口径一致）
        ReceivedSplit availableSplit = splitReceivedBySupplement(receivedStatsByKey, expectKeys);

        // 同键已有活跃结佣单：用于给「待发起」单据算到账切片窗口，
        // 保证发起页实收与发起后结佣列表/详情完全一致（有更早单则下界=最早未结佣期，有更晚同向单则上界=其期间）
        Map<String, List<CommissionApplication>> existingAppsByKey = new HashMap<>();
        for (List<String> chunk : chunkKeys(expectKeys)) {
            for (CommissionApplication app : applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
                .in(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED,
                    ApplicationStatus.APPROVED, ApplicationStatus.LOCKED)
                .and(w -> w.in(CommissionApplication::getContractNo, chunk)
                    .or().in(CommissionApplication::getOrderNo, chunk)))) {
                if (StringUtils.isNotBlank(app.getContractNo())) {
                    existingAppsByKey.computeIfAbsent(app.getContractNo(), k -> new ArrayList<>()).add(app);
                }
                if (StringUtils.isNotBlank(app.getOrderNo())) {
                    existingAppsByKey.computeIfAbsent(app.getOrderNo(), k -> new ArrayList<>()).add(app);
                }
            }
        }

        List<CommissionContractVo> all = new ArrayList<>();
        for (Map.Entry<String, List<PerformanceContractSummaryDTO>> entry : grouped.entrySet()) {
            List<PerformanceContractSummaryDTO> group = entry.getValue();
            PerformanceContractSummaryDTO c = group.get(0);
            Map<String, PerformanceContractSummaryDTO> byPeriod = unsettledByKey.get(entry.getKey());
            if (byPeriod == null && StringUtils.isNotBlank(c.getContractNo())) {
                // 订单行自身无未结佣新签时才考虑合同键退化，且仅当合同键分组确为「合同级事实」
                // （新签事实 order_no 为空或误填合同号的历史脏数据）才允许；同合同多订单下
                // 其它订单的新签事实（order_no 为具体订单）不得借给本行，避免已结佣订单重复成行、
                // 金额串单（2026-11-22 合同 100016183366 案例）
                Map<String, PerformanceContractSummaryDTO> byContract = unsettledByKey.get(c.getContractNo());
                if (byContract != null && byContract.values().stream().allMatch(u ->
                    StringUtils.isBlank(u.getOrderNo()) || c.getContractNo().equals(u.getOrderNo()))) {
                    byPeriod = byContract;
                }
            }
            if (byPeriod == null) {
                continue;
            }
            // 正负向拆分（2026-11-02 定稿）：同一业务键同时存在未结佣正、负新签时，
            // 正向一行、负向一行，各自只合并同方向实收，不再按净额隐藏一侧
            DirectionAgg pos = new DirectionAgg(false);
            DirectionAgg neg = new DirectionAgg(true);
            for (PerformanceContractSummaryDTO u : byPeriod.values()) {
                if (u.getPositiveAmount() != null && u.getPositiveAmount().signum() != 0) {
                    pos.add(u, u.getPositiveAmount());
                }
                if (u.getNegativeAmount() != null && u.getNegativeAmount().signum() != 0) {
                    neg.add(u, u.getNegativeAmount());
                }
            }
            String statKey = summaryBizKey(c);
            List<PerformanceContractSummaryDTO> stats = availableSplit.statsForAttribution().get(statKey);
            List<CommissionApplication> existingApps = existingAppsByKey.get(statKey);
            // 只有无订单号的历史合同级行才退化到合同键；有订单号的行只认本订单键，
            // 避免用同合同其它订单的在途单据计算本行实收到账窗口（2026-11-22 合同 100016183366 案例）
            if (StringUtils.isBlank(c.getOrderNo())) {
                if (stats == null && StringUtils.isNotBlank(c.getContractNo())) {
                    stats = availableSplit.statsForAttribution().get(c.getContractNo());
                }
                if (existingApps == null && StringUtils.isNotBlank(c.getContractNo())) {
                    existingApps = existingAppsByKey.get(c.getContractNo());
                }
            }
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, c.getBizType());
            List<String> supplementPeriods = supplementPeriodsOf(availableSplit.supplementKeyPeriods(), statKey);
            addAvailableRow(all, c, pos, stats, existingApps, factor, supplementPeriods, neg.isEmpty());
            addAvailableRow(all, c, neg, stats, existingApps, factor, supplementPeriods, false);
        }

        int total = all.size();
        int pageNum = pageQuery.getPageNum() != null ? pageQuery.getPageNum() : 1;
        int pageSize = pageQuery.getPageSize() != null ? pageQuery.getPageSize() : 20;
        int from = Math.min((pageNum - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);
        List<CommissionContractVo> pageRows = new ArrayList<>(all.subList(from, to));

        PageResult<CommissionContractVo> result = PageResult.build(pageRows, (long) total);
        Map<String, Object> summary = new HashMap<>();
        // 正负并存时会拆两行，合同数按业务键（订单号优先/合同号优先归一）去重统计
        summary.put("contractCount", all.stream()
            .map(r -> normalizedBizKey(r.getBizType(), r.getOrderNo(), r.getContractNo()))
            .filter(StringUtils::isNotBlank)
            .distinct()
            .count());
        summary.put("employeeCount", performanceQueryPort.countDistinctEmployeesByKeys(null,
            all.stream().flatMap(r -> {
                Set<String> keys = new HashSet<String>();
                if (StringUtils.isNotBlank(r.getContractNo())) keys.add(r.getContractNo());
                if (StringUtils.isNotBlank(r.getOrderNo())) keys.add(r.getOrderNo());
                return keys.stream();
            }).collect(Collectors.toSet()), FACT_TYPE_REAL));
        summary.put("detailCount", all.stream().mapToLong(CommissionContractVo::getDetailCount).sum());
        summary.put("totalAmount", all.stream()
            .map(r -> r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        // 折算后合计：结佣业绩折算后 + 新签业绩折算后，汇总条在原始合计旁并排展示
        summary.put("totalConvertedAmount", all.stream()
            .map(r -> r.getConvertedAmount() != null ? r.getConvertedAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        summary.put("totalExpectedAmount", all.stream()
            .map(r -> r.getExpectedAmount() != null ? r.getExpectedAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        summary.put("totalExpectedConvertedAmount", all.stream()
            .map(r -> r.getExpectedConvertedAmount() != null ? r.getExpectedConvertedAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        summary.put("totalReceivedAmount", all.stream()
            .map(r -> r.getReceivedAmount() != null ? r.getReceivedAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        summary.put("totalReceivedNegativeAmount", all.stream()
            .map(r -> r.getReceivedNegativeAmount() != null ? r.getReceivedNegativeAmount() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        // 净额合计：有正/负/净额的行取净额，负向行取自身实收，避免与净额行重复
        summary.put("totalReceivedNetAmount", all.stream()
            .map(r -> r.getReceivedNetAmount() != null
                ? r.getReceivedNetAmount()
                : (r.getReceivedAmount() != null ? r.getReceivedAmount() : BigDecimal.ZERO))
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        result.setSummary(summary);
        return result;
    }

    /**
     * 未结佣新签按「业务键 + 新签归属期」归集（结佣发起页按业务键合并成一行（内部仍按归属期聚合））。
     * <p>
     * 一条事实行同时计入订单号键与合同号键（两键均命中输入集合且不相等时），
     * 与 {@code sumUnsettledExpectAmountsByKeys} 口径一致；同键同期的多行金额/条数相加、人数取最大。
     * 期次倒序（最新期间在前），便于列表按自然顺序展示。
     */
    private Map<String, Map<String, PerformanceContractSummaryDTO>> loadUnsettledExpectGroups(
            Set<String> keys, Long employeeId) {
        Map<String, Map<String, PerformanceContractSummaryDTO>> result = new HashMap<>();
        for (PerformanceContractSummaryDTO g
            : performanceQueryPort.listUnsettledExpectGroupsByKeys(keys, employeeId)) {
            String period = StringUtils.trimToNull(g.getPeriod());
            if (period == null) {
                continue;
            }
            String orderKey = StringUtils.isNotBlank(g.getOrderNo()) && keys.contains(g.getOrderNo())
                ? g.getOrderNo() : null;
            String contractKey = StringUtils.isNotBlank(g.getContractNo()) && keys.contains(g.getContractNo())
                ? g.getContractNo() : null;
            if (orderKey != null) {
                mergeUnsettledPeriod(result, orderKey, period, g);
            }
            if (contractKey != null && !contractKey.equals(orderKey)) {
                mergeUnsettledPeriod(result, contractKey, period, g);
            }
        }
        return result;
    }

    private void mergeUnsettledPeriod(Map<String, Map<String, PerformanceContractSummaryDTO>> result,
                                      String key, String period, PerformanceContractSummaryDTO g) {
        Map<String, PerformanceContractSummaryDTO> byPeriod =
            result.computeIfAbsent(key, k -> new java.util.TreeMap<>(Comparator.reverseOrder()));
        PerformanceContractSummaryDTO row = byPeriod.get(period);
        if (row == null) {
            row = new PerformanceContractSummaryDTO();
            row.setOrderNo(g.getOrderNo());
            row.setContractNo(g.getContractNo());
            row.setPeriod(period);
            row.setExpectedAmount(BigDecimal.ZERO);
            row.setPositiveAmount(BigDecimal.ZERO);
            row.setNegativeAmount(BigDecimal.ZERO);
            row.setDetailCount(0L);
            row.setEmployeeCount(0L);
            byPeriod.put(period, row);
        }
        row.setExpectedAmount(row.getExpectedAmount()
            .add(g.getExpectedAmount() == null ? BigDecimal.ZERO : g.getExpectedAmount()));
        row.setPositiveAmount(row.getPositiveAmount()
            .add(g.getPositiveAmount() == null ? BigDecimal.ZERO : g.getPositiveAmount()));
        row.setNegativeAmount(row.getNegativeAmount()
            .add(g.getNegativeAmount() == null ? BigDecimal.ZERO : g.getNegativeAmount()));
        row.setDetailCount(row.getDetailCount() + g.getDetailCount());
        row.setEmployeeCount(Math.max(row.getEmployeeCount(), g.getEmployeeCount()));
        if (g.getEmployeeKeys() != null) {
            row.setEmployeeKeys(row.getEmployeeKeys() == null ? g.getEmployeeKeys()
                : row.getEmployeeKeys() + "," + g.getEmployeeKeys());
        }
    }

    /**
     * 可发起合同行 VO：无申请单，金额取新签应收合计。
     */
    private CommissionContractVo toAvailableContractVO(PerformanceContractSummaryDTO c, BigDecimal factor) {
        CommissionContractVo vo = new CommissionContractVo();
        vo.setContractNo(c.getContractNo());
        vo.setOrderNo(c.getOrderNo());
        vo.setBizType(c.getBizType());
        vo.setPropertyAddress(c.getPropertyAddress());
        vo.setBusinessDate(c.getBusinessDate());
        vo.setEmployeeCount(c.getEmployeeCount());
        vo.setDetailCount(c.getDetailCount());
        vo.setExpectedAmount(c.getExpectedAmount());
        vo.setPeriod(c.getPeriod());
        vo.setReceivedStatus(c.getReceivedStatus());
        // 可发起合同：金额 = 新签应收合计（与发起后申请单金额口径一致）
        vo.setAmount(c.getExpectedAmount());
        vo.setConvertedAmount(conversionFactorPort.convert(vo.getAmount(), factor));
        vo.setExpectedConvertedAmount(conversionFactorPort.convert(c.getExpectedAmount(), factor));
        // 实收金额 = PERF_REAL 合计（审批单快照 received_amount）
        vo.setReceivedAmount(c.getAmount());
        vo.setStatus("AVAILABLE");
        return vo;
    }

    /** 发起页未结佣新签按方向聚合结果（正向/负向各一份，互不抵消）。 */
    private static final class DirectionAgg {
        private final boolean negative;
        private BigDecimal amount = BigDecimal.ZERO;
        private long detailCount;
        private final List<String> periods = new ArrayList<>();
        private final Set<String> employeeKeys = new HashSet<>();

        private DirectionAgg(boolean negative) {
            this.negative = negative;
        }

        private void add(PerformanceContractSummaryDTO u, BigDecimal directionAmount) {
            amount = amount.add(directionAmount);
            detailCount += u.getDetailCount();
            String p = StringUtils.trimToNull(u.getPeriod());
            if (p != null) {
                periods.add(p);
            }
            if (u.getEmployeeKeys() != null) {
                for (String key : u.getEmployeeKeys().split(",")) {
                    String k = StringUtils.trimToNull(key);
                    if (k != null) {
                        employeeKeys.add(k);
                    }
                }
            }
        }

        private boolean isEmpty() {
            return periods.isEmpty();
        }
    }

    /**
     * 发起页单方向行：金额 = 该方向未结佣新签合计；实收 = 该「待发起单」按到账月会归属到的有效实收。
     * <p>待发起单视作期间 = 最早未结佣期，与同键已有同向活跃单一起切片：窗口下界 = 已有更早同向单时
     * 取该最早未结佣期（否则承接更早到账），上界 = 下一张已有同向单期间。与结佣列表/详情口径一致。
     */
    private void addAvailableRow(List<CommissionContractVo> all, PerformanceContractSummaryDTO c, DirectionAgg agg,
                                 List<PerformanceContractSummaryDTO> stats, List<CommissionApplication> existingApps,
                                 BigDecimal factor, List<String> supplementPeriods, boolean showNet) {
        if (agg.isEmpty() || agg.amount.signum() == 0) {
            return;
        }
        boolean hasNegativeApp = false;
        if (existingApps != null) {
            for (CommissionApplication app : existingApps) {
                if (app.getTotalAmount() != null && app.getTotalAmount().signum() < 0) {
                    hasNegativeApp = true;
                    break;
                }
            }
        }
        // 同键已有负向结佣单时，负向实收可能已归属该单，正向行不再挂净额，避免重复展示
        boolean netVisible = showNet && !agg.negative && !hasNegativeApp;
        String minPeriod = agg.periods.stream().min(String::compareTo).orElse(null);
        String nextPeriod = null;
        boolean lowerUnbounded = true;
        if (existingApps != null && minPeriod != null) {
            for (CommissionApplication app : existingApps) {
                boolean isNeg = app.getTotalAmount() != null && app.getTotalAmount().signum() < 0;
                String p = StringUtils.trimToNull(app.getPeriod());
                if (p == null || isNeg != agg.negative) {
                    continue;
                }
                if (p.compareTo(minPeriod) < 0) {
                    lowerUnbounded = false;
                } else if (p.compareTo(minPeriod) > 0 && (nextPeriod == null || p.compareTo(nextPeriod) < 0)) {
                    nextPeriod = p;
                }
            }
        }
        BigDecimal receivedSum = BigDecimal.ZERO;
        BigDecimal originalSum = BigDecimal.ZERO;
        BigDecimal positiveSum = BigDecimal.ZERO;
        BigDecimal negativeSum = BigDecimal.ZERO;
        if (stats != null && minPeriod != null) {
            for (PerformanceContractSummaryDTO s : stats) {
                String p = StringUtils.trimToNull(s.getPeriod());
                if (p == null
                    || (nextPeriod != null && p.compareTo(nextPeriod) >= 0)
                    || (!lowerUnbounded && p.compareTo(minPeriod) < 0)) {
                    continue;
                }
                BigDecimal recv = agg.negative
                    ? s.getReceivedNegativeAmount() : s.getReceivedPositiveAmount();
                BigDecimal orig = agg.negative
                    ? s.getReceivedOriginalNegativeAmount() : s.getReceivedOriginalPositiveAmount();
                if (recv != null) {
                    receivedSum = receivedSum.add(recv);
                }
                if (orig != null) {
                    originalSum = originalSum.add(orig);
                }
                if (netVisible) {
                    if (s.getReceivedPositiveAmount() != null) {
                        positiveSum = positiveSum.add(s.getReceivedPositiveAmount());
                    }
                    if (s.getReceivedNegativeAmount() != null) {
                        negativeSum = negativeSum.add(s.getReceivedNegativeAmount());
                    }
                }
            }
        }
        CommissionContractVo row = toAvailableContractVO(c, factor);
        // 单期展示 period，多期展示 periods（前端已按 periods 非空判定跨期合并行）
        row.setPeriod(agg.periods.get(0));
        row.setPeriods(agg.periods.size() > 1 ? String.join("、", agg.periods) : null);
        row.setAmount(agg.amount);
        row.setConvertedAmount(conversionFactorPort.convert(agg.amount, factor));
        row.setExpectedAmount(agg.amount);
        row.setExpectedConvertedAmount(conversionFactorPort.convert(agg.amount, factor));
        row.setDetailCount(agg.detailCount);
        row.setEmployeeCount((long) agg.employeeKeys.size());
        row.setReceivedAmount(receivedSum);
        if (netVisible) {
            row.setReceivedPositiveAmount(positiveSum);
            row.setReceivedNegativeAmount(negativeSum);
            row.setReceivedNetAmount(positiveSum.add(negativeSum));
        }
        // 实收归属窗口/方向随行下发：前端详情弹窗按同一窗口取明细；
        // 无负向新签行时另下发正/负/净额，详情正负分列展示
        row.setReceivedWindowStart(lowerUnbounded ? null : minPeriod);
        row.setReceivedWindowEnd(nextPeriod);
        row.setReceivedDirection(agg.negative ? "NEG" : "POS");
        row.setReceivedExcludePeriods(supplementPeriods);
        if (originalSum.compareTo(receivedSum) != 0) {
            row.setReceivedAmountAdjusted(true);
            row.setOriginalReceivedAmount(originalSum);
        }
        all.add(row);
    }

    /**
     * 批量标记当前页合同是否存在已生效的「增加角色人」（口径与新签合同列表一致）。
     * 合同号/订单号双键匹配；不逐行查询。
     */
    private void fillAddMemberMark(String period, List<CommissionContractVo> pageRows) {
        if (pageRows == null || pageRows.isEmpty()) {
            return;
        }
        Set<String> keys = new HashSet<>();
        for (CommissionContractVo r : pageRows) {
            if (StringUtils.isNotBlank(r.getContractNo())) {
                keys.add(r.getContractNo());
            }
            if (StringUtils.isNotBlank(r.getOrderNo())) {
                keys.add(r.getOrderNo());
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        Set<String> hit = new HashSet<>(itemMapper.selectAddMemberBizKeys(period, keys));
        for (CommissionContractVo r : pageRows) {
            // 补收只读行不绑定新签事实/结佣明细，不参与「新增角色人」标记
            if (RECEIVED_ONLY_STATUS.equals(r.getStatus())) {
                continue;
            }
            r.setHasAddMember(hit.contains(r.getContractNo()) || hit.contains(r.getOrderNo()));
        }
    }

    /**
     * 合同行兜底排序（签约时间相同时）：订单号（空取合同号）升序，仍相同按申请单 ID 倒序。
     * 与新签/实收列表 SQL 的 COALESCE(order_no, contract_no), id DESC 口径一致。
     */
    private static int compareContractRow(CommissionContractVo a, CommissionContractVo b) {
        String ka = StringUtils.isNotBlank(a.getOrderNo()) ? a.getOrderNo() : a.getContractNo();
        String kb = StringUtils.isNotBlank(b.getOrderNo()) ? b.getOrderNo() : b.getContractNo();
        if (ka == null && kb == null) {
            return 0;
        }
        if (ka == null) {
            return 1;
        }
        if (kb == null) {
            return -1;
        }
        int byKey = ka.compareTo(kb);
        if (byKey != 0) {
            return byKey;
        }
        Long ia = a.getApplicationId();
        Long ib = b.getApplicationId();
        if (ia == null && ib == null) {
            return 0;
        }
        if (ia == null) {
            return 1;
        }
        if (ib == null) {
            return -1;
        }
        return ib.compareTo(ia);
    }

    /** 合同汇总行 → 统一业务键（与实收 SQL 的 biz_key 归一规则一致）。 */
    private static String summaryBizKey(PerformanceContractSummaryDTO c) {
        return normalizedBizKey(c.getBizType(), c.getOrderNo(), c.getContractNo());
    }

    /**
     * 统一业务键归一（与实收 SQL 的 biz_key 规则一致）：
     * 一手房/房产金融/家装荐客订单号优先、合同号兜底；其余合同号优先、订单号兜底。
     */
    private static String normalizedBizKey(String bizType, String orderNo, String contractNo) {
        boolean orderFirst = "一手房".equals(bizType) || "房产金融".equals(bizType) || "家装荐客".equals(bizType) || "金融".equals(bizType);
        if (orderFirst) {
            return StringUtils.isNotBlank(orderNo) ? orderNo : contractNo;
        }
        return StringUtils.isNotBlank(contractNo) ? contractNo : orderNo;
    }

    /**
     * 同业务键是否存在活跃（审批中/已通过/已锁定）的负向结佣单。
     */
    private static boolean hasActiveNegativeApp(List<CommissionApplication> apps) {
        if (apps == null) {
            return false;
        }
        for (CommissionApplication app : apps) {
            if (app.getStatus() == null || app.getTotalAmount() == null
                || app.getStatus() == ApplicationStatus.REJECTED || app.getStatus() == ApplicationStatus.CANCELLED) {
                continue;
            }
            if (app.getTotalAmount().signum() < 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 实收按到账月归属结佣单（同业务键、同方向）：
     * 每笔有效实收归属「期间不晚于实收月」的最晚一张同向单；早于全部同向单归属最早一张；
     * 晚于全部同向单归属最后一张（锁定单继续吸收后续到账）。各单份额互不重叠。
     * <p>
     * 无负向结佣单时，负向实收按同一归属规则挂到正向单上（仅展示用，不并入 receivedAmount）。
     *
     * @return appId → [实收合计, 链原值合计, 展示用负向实收]
     */
    private Map<Long, BigDecimal[]> attributeReceivedByApp(List<CommissionApplication> appsForKey,
                                                           List<PerformanceContractSummaryDTO> periodStats) {
        Map<Long, BigDecimal[]> result = new HashMap<>();
        if (appsForKey == null || appsForKey.isEmpty() || periodStats == null || periodStats.isEmpty()) {
            return result;
        }
        List<CommissionApplication> posApps = new ArrayList<>();
        List<CommissionApplication> negApps = new ArrayList<>();
        for (CommissionApplication app : appsForKey) {
            if (app.getId() == null || app.getTotalAmount() == null || app.getStatus() == null
                || app.getStatus() == ApplicationStatus.REJECTED || app.getStatus() == ApplicationStatus.CANCELLED) {
                continue;
            }
            (app.getTotalAmount().signum() < 0 ? negApps : posApps).add(app);
        }
        Comparator<CommissionApplication> order = Comparator
            .comparing((CommissionApplication a) -> StringUtils.trimToEmpty(a.getPeriod()))
            .thenComparing(a -> a.getId() == null ? 0L : a.getId());
        posApps.sort(order);
        negApps.sort(order);
        boolean displayNegativeOnPositive = negApps.isEmpty();
        for (PerformanceContractSummaryDTO stat : periodStats) {
            String statPeriod = StringUtils.trimToNull(stat.getPeriod());
            if (statPeriod == null) {
                continue;
            }
            if (stat.getReceivedPositiveAmount() != null && stat.getReceivedPositiveAmount().signum() != 0) {
                assignReceived(result, posApps, statPeriod,
                    stat.getReceivedPositiveAmount(), stat.getReceivedOriginalPositiveAmount());
            }
            if (stat.getReceivedNegativeAmount() != null && stat.getReceivedNegativeAmount().signum() != 0) {
                if (displayNegativeOnPositive) {
                    assignDisplayNegative(result, posApps, statPeriod, stat.getReceivedNegativeAmount());
                } else {
                    assignReceived(result, negApps, statPeriod,
                        stat.getReceivedNegativeAmount(), stat.getReceivedOriginalNegativeAmount());
                }
            }
        }
        return result;
    }

    private void assignReceived(Map<Long, BigDecimal[]> result, List<CommissionApplication> apps, String statPeriod,
                                BigDecimal received, BigDecimal original) {
        CommissionApplication target = pickReceivedApp(apps, statPeriod);
        if (target == null) {
            return;
        }
        BigDecimal[] slot = result.computeIfAbsent(target.getId(),
            k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
        slot[0] = slot[0].add(received);
        slot[1] = slot[1].add(original == null ? received : original);
    }

    /** 无负向单时，把负向实收按同归属规则挂到正向单，仅累加展示位。 */
    private void assignDisplayNegative(Map<Long, BigDecimal[]> result, List<CommissionApplication> apps,
                                       String statPeriod, BigDecimal received) {
        CommissionApplication target = pickReceivedApp(apps, statPeriod);
        if (target == null) {
            return;
        }
        BigDecimal[] slot = result.computeIfAbsent(target.getId(),
            k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
        slot[2] = slot[2].add(received);
    }

    /** 取期间不晚于实收月的最晚一张；没有则取最早一张。 */
    private CommissionApplication pickReceivedApp(List<CommissionApplication> apps, String statPeriod) {
        if (apps.isEmpty()) {
            return null;
        }
        CommissionApplication picked = apps.get(0);
        for (CommissionApplication app : apps) {
            if (StringUtils.trimToEmpty(app.getPeriod()).compareTo(statPeriod) <= 0) {
                picked = app;
            }
        }
        return picked;
    }

    /**
     * 实收按到账月拆分（2026-11-03，7.6）：识别补收月
     * （到账月 P 无正向新签事实、且该业务键在 ≤P 已发生退单/负向新签时的正向到账），
     * 补收金额从归属切片中剔除、单独成只读行，不并入任何结佣单或发起行。
     *
     * @param receivedStatsByKey 业务键 → 逐期实收（按期间升序）
     * @param bizKeys            候选业务键集合（合同号/订单号）
     */
    private ReceivedSplit splitReceivedBySupplement(
            Map<String, List<PerformanceContractSummaryDTO>> receivedStatsByKey, Collection<String> bizKeys) {
        Map<String, Map<String, boolean[]>> expectSignsByKey = new HashMap<>();
        for (List<String> chunk : chunkKeys(bizKeys)) {
            for (PerformanceFactSummaryDTO f : performanceQueryPort.findActiveByBizKeys(chunk, FACT_TYPE_EXPECT)) {
                String p = StringUtils.trimToNull(f.getPeriod());
                if (p == null || f.getAmount() == null || f.getAmount().signum() == 0) {
                    continue;
                }
                String k = normalizedBizKey(f.getBizType(), f.getOrderNo(), f.getContractNo());
                if (k == null) {
                    continue;
                }
                boolean[] signs = expectSignsByKey.computeIfAbsent(k, x -> new HashMap<>())
                    .computeIfAbsent(p, x -> new boolean[2]);
                signs[f.getAmount().signum() > 0 ? 0 : 1] = true;
            }
        }
        Map<String, List<PerformanceContractSummaryDTO>> supplementStatsByKey = new HashMap<>();
        Set<String> supplementKeyPeriods = new HashSet<>();
        for (Map.Entry<String, List<PerformanceContractSummaryDTO>> e : receivedStatsByKey.entrySet()) {
            Map<String, boolean[]> signs = expectSignsByKey.getOrDefault(e.getKey(), Collections.emptyMap());
            boolean refundBefore = false;
            for (PerformanceContractSummaryDTO stat : e.getValue()) {
                String p = StringUtils.trimToNull(stat.getPeriod());
                if (p == null) {
                    continue;
                }
                boolean[] s = signs.get(p);
                boolean hasPositiveInMonth = s != null && s[0];
                if (refundBefore && !hasPositiveInMonth
                    && stat.getReceivedPositiveAmount() != null
                    && stat.getReceivedPositiveAmount().signum() > 0) {
                    supplementStatsByKey.computeIfAbsent(e.getKey(), x -> new ArrayList<>()).add(stat);
                    supplementKeyPeriods.add(e.getKey() + '|' + p);
                }
                if (s != null && s[1]) {
                    refundBefore = true;
                }
            }
        }
        Map<String, List<PerformanceContractSummaryDTO>> statsForAttribution = new HashMap<>();
        for (Map.Entry<String, List<PerformanceContractSummaryDTO>> e : receivedStatsByKey.entrySet()) {
            List<PerformanceContractSummaryDTO> list = new ArrayList<>(e.getValue().size());
            for (PerformanceContractSummaryDTO stat : e.getValue()) {
                if (supplementKeyPeriods.contains(
                    e.getKey() + '|' + StringUtils.trimToEmpty(stat.getPeriod()))) {
                    continue;
                }
                list.add(stat);
            }
            statsForAttribution.put(e.getKey(), list);
        }
        return new ReceivedSplit(statsForAttribution, supplementStatsByKey, supplementKeyPeriods);
    }

    /** 实收拆分结果：归属用（剔除补收）/ 补收只读行数据 / 补收键期间。 */
    private record ReceivedSplit(
            Map<String, List<PerformanceContractSummaryDTO>> statsForAttribution,
            Map<String, List<PerformanceContractSummaryDTO>> supplementStatsByKey,
            Set<String> supplementKeyPeriods) {
    }

    /** 取某业务键的补收期间（补收不并入任何结佣单/发起行，详情弹窗按同口径剔除）。 */
    private List<String> supplementPeriodsOf(Set<String> supplementKeyPeriods, String bizKey) {
        if (bizKey == null || supplementKeyPeriods == null || supplementKeyPeriods.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        String prefix = bizKey + '|';
        List<String> periods = new ArrayList<>();
        for (String kp : supplementKeyPeriods) {
            if (kp.startsWith(prefix)) {
                periods.add(kp.substring(prefix.length()));
            }
        }
        return periods;
    }

    /** 退单冲减结佣单判定：单号 TD 前缀（退单执行时生成，与正常结佣单区分）。 */
    private boolean isRefundApply(CommissionApplication app) {
        return app.getApplyNo() != null && app.getApplyNo().startsWith("TD");
    }

    /** 终态申请单判定：驳回、作废（明细已冲销、事实已释放，不再产生结佣业绩）。 */
    private boolean isTerminalStatus(String status) {
        return ApplicationStatus.REJECTED.getCode().equals(status)
            || ApplicationStatus.CANCELLED.getCode().equals(status);
    }

    /**
     * 合同汇总 + 申请单 → 列表行 VO；有单时金额/条数以申请单聚合为准（0 值事实不入单）。
     *
     * @param factor 该合同 bizType 的折算因子（调用方批量取好后传入，避免逐行回表）
     */
    private CommissionContractVo toContractVO(String period, boolean periodClosed, PerformanceContractSummaryDTO c,
                                              CommissionApplication app, String status, BigDecimal factor) {
        CommissionContractVo vo = new CommissionContractVo();
        vo.setPeriod(period);
        vo.setPeriodClosed(periodClosed);
        vo.setContractNo(c.getContractNo());
        vo.setOrderNo(c.getOrderNo());
        vo.setBizType(c.getBizType());
        vo.setPropertyAddress(c.getPropertyAddress());
        vo.setBusinessDate(c.getBusinessDate());
        vo.setEmployeeCount(c.getEmployeeCount());
        vo.setStatus(status);
        // 新签业绩 = 该单实际绑定的新签合计（提交快照），不再取「截至该期累计」：
        // 同一合同多张正向单按单累加不会重复计入历史期间（P1-4）；且与补收/退单行的
        // 方向金额口径一致（06=841.50、07=-701.26，合计 140.24）
        vo.setExpectedAmount(app != null && app.getExpectedAmount() != null
            ? app.getExpectedAmount() : c.getExpectedAmount());
        vo.setReceivedStatus(c.getReceivedStatus());
        if (app != null) {
            vo.setApplicationId(app.getId());
            vo.setApplyNo(app.getApplyNo());
            vo.setApplicantId(app.getApplicantId());
            vo.setCreateTime(app.getCreateTime());
            vo.setDeptId(app.getDeptId());
            vo.setAmount(app.getTotalAmount());
            vo.setDetailCount(app.getItemCount() == null ? 0 : app.getItemCount());
            vo.setAligned(app.getAligned());
            vo.setCurrentNode(app.getCurrentNode());
            // 不在此用「快照 vs 期间累计」判定已调整：两者口径不同（累计含历史期间与正负净额），
            // 金额不等不代表发生调整，会误报「假调整」；调整标记由详情页按事实链判定
        } else {
            // 未发起结佣：结佣业绩金额 = 新签应收合计（expectedAmount），实收仅做门控不参与金额
            vo.setAmount(c.getExpectedAmount());
            vo.setDetailCount(c.getDetailCount());
        }
        // 实收金额 = PERF_REAL 事实合计（合同维度，c.amount 来自 FACT_TYPE_REAL 查询）
        vo.setReceivedAmount(c.getAmount());
        // 折算后金额：合同维度聚合行无 factId，按本行 bizType 的因子折算（同一合同同一因子，应收/实收同因子）
        vo.setConvertedAmount(conversionFactorPort.convert(vo.getAmount(), factor));
        vo.setExpectedConvertedAmount(conversionFactorPort.convert(vo.getExpectedAmount(), factor));
        // 调整前应收的折算后金额：与当前值同一因子，仅在原值存在时输出（无调整时保持 null，前端不展示）
        if (vo.getOriginalExpectedAmount() != null) {
            vo.setOriginalExpectedConvertedAmount(
                conversionFactorPort.convert(vo.getOriginalExpectedAmount(), factor));
        }
        return vo;
    }

    private boolean containsKeyword(PerformanceContractSummaryDTO c, String keyword) {
        return (c.getContractNo() != null && c.getContractNo().contains(keyword))
            || (c.getOrderNo() != null && c.getOrderNo().contains(keyword))
            || (c.getPropertyAddress() != null && c.getPropertyAddress().contains(keyword));
    }

    public CommissionApplication getApplication(Long applicationId) {
        CommissionApplication application = applicationMapper.selectById(applicationId);
        if (application == null) {
            throw new ServiceException("结佣申请单不存在：" + applicationId);
        }
        // 应收展示当前 ACTIVE 值（含已生效调整），与快照不一致时标「已调整」
        fillExpectedAdjusted(application);
        // 签约/认购时间同口径回填：快照为发起时 LocalDate.atStartOfDay() 丢失时分秒，详情取实时事实值
        fillBusinessDateFromFact(application);
        return application;
    }

    /** 按申请单 ID 查流程实例 ID */
    public Long getInstanceId(Long applicationId) {
        return approvalPort.instanceId(BizType.COMMISSION, applicationId);
    }

    /**
     * 查当前 ACTIVE PERF_EXPECT 合计，与申请单快照比较：
     * 不一致时置 expectedAdjusted=true，并用当前值覆盖 expectedAmount 供前端展示。
     * <p>金额口径当月+历史<b>合并</b>（与 loadExpectItemFacts 2026-09-30 定稿一致）：
     * 当月与历史（&lt;实收月）均有非零新签时合并求和——冲正/红冲负数镜像落在当月，
     * 若「当月优先」排斥历史会把新签金额算成负数；未来月（&gt;申请单期间）不参与。
     */
    private void fillExpectedAdjusted(CommissionApplication app) {
        if (app == null || StringUtils.isBlank(app.getPeriod())
            || (StringUtils.isBlank(app.getContractNo()) && StringUtils.isBlank(app.getOrderNo()))) {
            return;
        }
        String lookupKey = StringUtils.isNotBlank(app.getContractNo()) ? app.getContractNo() : app.getOrderNo();
        List<PerformanceFactSummaryDTO> allExpects =
            performanceQueryPort.findActiveByBizKeys(java.util.List.of(lookupKey), FACT_TYPE_EXPECT);
        BigDecimal currentExpected = BigDecimal.ZERO;
        for (PerformanceFactSummaryDTO e : allExpects) {
            if (e.getAmount() == null || e.getAmount().signum() == 0) {
                continue;
            }
            String ep = e.getPeriod();
            if (app.getPeriod().equals(ep) || (ep != null && ep.compareTo(app.getPeriod()) < 0)) {
                currentExpected = currentExpected.add(e.getAmount());
            }
        }
        if (app.getExpectedAmount() != null && app.getExpectedAmount().compareTo(currentExpected) != 0) {
            app.setExpectedAdjusted(true);
        }
        // 保留提交快照作为「调整前」值，再覆盖为当前值（供详情「应收合计」展示「原值 → 调整后值」）
        app.setOriginalExpectedAmount(app.getExpectedAmount());
        app.setExpectedAmount(currentExpected);
    }

    /**
     * 签约/认购时间实时回填（仅覆盖内存展示值，不落库）。
     * <p>
     * 申请单 business_date 快照在发起时由 {@code LocalDate.atStartOfDay()} 写入，时分秒恒为 00:00:00；
     * 列表行始终取实时事实聚合 {@code MAX(COALESCE(raw_json.signDate, business_date))}（含真实时分秒），
     * 详情按与列表完全同源的合同汇总回填，保证两者口径一致；合同已无 ACTIVE 事实时保留原快照。
     */
    private void fillBusinessDateFromFact(CommissionApplication app) {
        if (app == null || StringUtils.isBlank(app.getPeriod())
            || (StringUtils.isBlank(app.getContractNo()) && StringUtils.isBlank(app.getOrderNo()))) {
            return;
        }
        performanceQueryPort.listContractSummaries(app.getPeriod(), null, FACT_TYPE_REAL, null, null).stream()
            .filter(c -> (StringUtils.isNotBlank(app.getContractNo())
                && app.getContractNo().equals(c.getContractNo()))
                || (StringUtils.isNotBlank(app.getOrderNo())
                && app.getOrderNo().equals(c.getOrderNo())))
            .map(PerformanceContractSummaryDTO::getBusinessDate)
            .filter(Objects::nonNull)
            .findFirst()
            .ifPresent(app::setBusinessDate);
    }

    /**
     * 按合同/订单跨期间查询结佣明细（列表未选期间时合并行的详情）。
     * <p>合并该合同全部期间申请单（含退单冲减单 TD）的明细，每行带 period 逐笔展示；
     * 头部沿用最近一张非退单申请单，结佣合计改按合并明细求和。
     */
    public Map<String, Object> getContractDetail(String contractNo, String orderNo) {
        if (StringUtils.isBlank(contractNo) && StringUtils.isBlank(orderNo)) {
            throw new ServiceException("合同号与订单号不能同时为空");
        }
        List<CommissionApplication> apps = applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
            .eq(StringUtils.isNotBlank(contractNo), CommissionApplication::getContractNo, contractNo)
            .eq(StringUtils.isNotBlank(orderNo), CommissionApplication::getOrderNo, orderNo)
            .ne(CommissionApplication::getStatus, "CANCELLED")
            .orderByAsc(CommissionApplication::getPeriod)
            .orderByAsc(CommissionApplication::getId));
        if (apps == null || apps.isEmpty()) {
            throw new ServiceException("该合同暂无结佣申请单");
        }
        CommissionApplication base = null;
        for (CommissionApplication a : apps) {
            if (isRefundApply(a)) {
                continue;
            }
            if (base == null || StringUtils.trimToEmpty(a.getPeriod())
                .compareTo(StringUtils.trimToEmpty(base.getPeriod())) >= 0) {
                base = a;
            }
        }
        if (base == null) {
            base = apps.get(apps.size() - 1);
        }
        java.util.TreeSet<String> periods = new java.util.TreeSet<>();
        List<com.panjia.commission.domain.vo.CommissionItemDetailVo> items = new ArrayList<>();
        for (CommissionApplication a : apps) {
            if (StringUtils.isNotBlank(a.getPeriod())) {
                periods.add(a.getPeriod());
            }
            List<com.panjia.commission.domain.vo.CommissionItemDetailVo> one = itemMapper.selectItemDetails(a.getId());
            if (one != null) {
                items.addAll(one);
            }
        }
        items.sort(java.util.Comparator
            .comparing((com.panjia.commission.domain.vo.CommissionItemDetailVo d) ->
                StringUtils.trimToEmpty(d.getPeriod()))
            .thenComparing(d -> d.getItemId() == null ? 0L : d.getItemId()));
        fillItemDetailConversion(items);
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (com.panjia.commission.domain.vo.CommissionItemDetailVo d : items) {
            if (d.getAmount() != null) {
                totalAmount = totalAmount.add(d.getAmount());
            }
        }
        base.setTotalAmount(totalAmount);
        base.setPeriod(String.join("、", periods));
        // 头部「新签合计」改取跨期 ACTIVE 新签净额（与合并列表行同口径）：
        // 基准单快照只是本单期间值，退单冲减场景会继续显示 437.87 与明细/列表净额 0 对不上
        List<String> expectKeys = new ArrayList<>(2);
        if (StringUtils.isNotBlank(base.getOrderNo())) {
            expectKeys.add(base.getOrderNo());
        }
        if (StringUtils.isNotBlank(base.getContractNo())) {
            expectKeys.add(base.getContractNo());
        }
        if (!expectKeys.isEmpty()) {
            Map<String, BigDecimal> expectNetMap = performanceQueryPort.sumExpectAmountsByKeysCrossPeriod(expectKeys);
            BigDecimal expectNet = StringUtils.isNotBlank(base.getOrderNo())
                ? expectNetMap.get(base.getOrderNo()) : null;
            if (expectNet == null && StringUtils.isNotBlank(base.getContractNo())) {
                expectNet = expectNetMap.get(base.getContractNo());
            }
            base.setExpectedAmount(expectNet != null ? expectNet : BigDecimal.ZERO);
            // 头部「折算后」由前端按明细行 expectedConvertedAmount 求和，负数行取到负值后自然归零
        }
        Map<String, Object> resp = new java.util.LinkedHashMap<>();
        resp.put("application", base);
        resp.put("items", items);
        return resp;
    }

    public List<CommissionItem> listItems(Long applicationId) {
        return itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
            .eq(CommissionItem::getApplicationId, applicationId)
            .orderByAsc(CommissionItem::getId));
    }

    /**
     * 查询申请单下每人结佣明细详情（列口径对齐实收明细详情）。
     * 过滤掉已冲销（REVERSED）行。
     */
    public List<com.panjia.commission.domain.vo.CommissionItemDetailVo> listItemDetails(Long applicationId) {
        List<com.panjia.commission.domain.vo.CommissionItemDetailVo> details = itemMapper.selectItemDetails(applicationId);
        fillItemDetailConversion(details);
        return details;
    }

    /**
     * 结佣明细折算填充：按明细自带的 bizType 批量取折算因子，计算
     * convertedAmount / expectedConvertedAmount。空集合安全。
     */
    private void fillItemDetailConversion(List<com.panjia.commission.domain.vo.CommissionItemDetailVo> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(
            details.stream()
                .map(com.panjia.commission.domain.vo.CommissionItemDetailVo::getBizType)
                .collect(Collectors.toSet()));
        for (com.panjia.commission.domain.vo.CommissionItemDetailVo d : details) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, d.getBizType());
            if (d.getAmount() != null) {
                d.setConvertedAmount(conversionFactorPort.convert(d.getAmount(), factor));
            }
            if (d.getExpectedAmount() != null) {
                d.setExpectedConvertedAmount(conversionFactorPort.convert(d.getExpectedAmount(), factor));
            }
            // 调整前应收的折算后金额：与当前值同一因子，仅在原值存在时输出
            if (d.getOriginalExpectedAmount() != null) {
                d.setOriginalConvertedAmount(conversionFactorPort.convert(d.getOriginalExpectedAmount(), factor));
            }
        }
    }

    public CommissionItem getItem(Long itemId) {
        CommissionItem item = itemMapper.selectById(itemId);
        if (item == null) {
            return null;
        }
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        if (scope.isUnrestricted()) {
            return item;
        }
        if (scope.isSelfOnly()) {
            Long selfEmployeeId = resolveCurrentEmployeeId();
            if (selfEmployeeId == null || !selfEmployeeId.equals(item.getEmployeeId())) {
                throw new ServiceException("无权查看该结佣明细");
            }
            return item;
        }
        if (item.getDeptId() == null || !scope.allowedDeptIdList().contains(item.getDeptId())) {
            throw new ServiceException("无权查看该结佣明细");
        }
        return item;
    }

    public PageResult<CommissionItem> listItems(com.panjia.commission.domain.bo.CommissionItemBo query, PageQuery pageQuery) {
        // 数据权限完全按角色 data_scope：全部→不限；部门范围→角色部门集合；仅本人→本人
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        LambdaQueryWrapper<CommissionItem> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), CommissionItem::getPeriod, query.getPeriod())
            .eq(query.getEmployeeId() != null, CommissionItem::getEmployeeId, query.getEmployeeId())
            .eq(StringUtils.isNotBlank(query.getStatus()), CommissionItem::getStatus,
                ItemStatus.fromCode(query.getStatus()))
            .eq(query.getApplicationId() != null, CommissionItem::getApplicationId, query.getApplicationId());
        if (scope.isSelfOnly()) {
            Long selfEmployeeId = resolveCurrentEmployeeId();
            if (selfEmployeeId == null) {
                return PageResult.build(List.of(), 0L);
            }
            wrapper.eq(CommissionItem::getEmployeeId, selfEmployeeId);
        } else {
            List<Long> deptIds = DeptScopeUtils.resolveQueryDeptIds(
                query.getDeptId(), deptService::selectDeptAndChildById, "结佣明细");
            if (deptIds != null) {
                if (deptIds.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(CommissionItem::getDeptId, deptIds);
            }
        }
        wrapper.orderByDesc(CommissionItem::getCreateTime);
        var page = itemMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(page.getRecords(), page.getTotal());
    }

    /** 当前登录用户对应的员工档案 ID（仅本人数据权限用） */
    private Long resolveCurrentEmployeeId() {
        try {
            Long userId = LoginHelper.getUserId();
            if (userId == null) {
                return null;
            }
            com.panjia.contracts.dto.EmployeeMainDataDTO emp = employeeMainDataQueryPort.getByUserId(userId);
            return emp == null ? null : emp.getEmployeeId();
        } catch (Exception e) {
            return null;
        }
    }

    public PageResult<CommissionConsumeLog> listConsumeLogs(com.panjia.commission.domain.bo.CommissionConsumeLogBo query,
                                                            PageQuery pageQuery) {
        LambdaQueryWrapper<CommissionConsumeLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), CommissionConsumeLog::getPeriod, query.getPeriod())
            .eq(StringUtils.isNotBlank(query.getEventType()), CommissionConsumeLog::getEventType, query.getEventType())
            .eq(StringUtils.isNotBlank(query.getEventId()), CommissionConsumeLog::getEventId, query.getEventId())
            .orderByDesc(CommissionConsumeLog::getCreateTime);
        var page = consumeLogMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(page.getRecords(), page.getTotal());
    }

    // ==================== 共用内部逻辑 ====================

    /**
     * 重算申请单聚合（item_count / total_amount，按未 REVERSED 明细）。
     */
    public void recalcAggregates(Long applicationId, CommissionApplication application) {
        CommissionApplication app = application != null ? application : applicationMapper.selectById(applicationId);
        if (app == null) {
            return;
        }
        List<CommissionItem> items = itemMapper.selectList(new LambdaQueryWrapper<CommissionItem>()
            .eq(CommissionItem::getApplicationId, applicationId)
            .ne(CommissionItem::getStatus, ItemStatus.REVERSED));
        app.setItemCount(items.size());
        app.setTotalAmount(items.stream()
            .map(CommissionItem::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        int rows = applicationMapper.updateById(app);
        if (rows == 0) {
            throw new ServiceException("申请单并发冲突，聚合重算失败，请重试：applicationId=" + applicationId);
        }
    }

    /**
     * 构建审批启动命令（业务编码/标题 + 流程变量），供适配器转译为引擎原生 StartProcessDTO + bizExt。
     * <p>
     * 不填的后果：flow_instance_biz_ext.business_title 为空，待办列表业务编码/业务标题两列全空，
     * 审批人只能看到一串技术编码，无法分辨审的是哪张单。
     */
    private ApprovalStartCmd buildStartCmd(CommissionApplication application) {
        ApprovalStartCmd cmd = ApprovalStartCmd.of(
            text(application.getApplyNo()),
            "结佣审批｜" + text(application.getContractNo())
                + " " + text(application.getPropertyAddress())
                + "｜账期" + text(application.getPeriod())
                + "｜应收" + text(application.getTotalAmount()));
        Map<String, Object> variables = new HashMap<>(4);
        variables.put("ignore", true);
        // T-04：发起流程时写入 realAmount/expectedAmount 初值，供互斥网关 skip_condition 求值；
        // 总监办理前 approve() 会再次更新为最新值。跳过逻辑与 updateAmountVariables 一致，
        // 覆盖总监发起时系统自动过总监节点的场景（该路径不经 approve，不会再次修改变量）。
        BigDecimal expectedAmount = application.getExpectedAmount() == null
            ? BigDecimal.ZERO : application.getExpectedAmount();
        boolean skipEnabled = Boolean.TRUE.equals(
            configService.getConfigBool(CONFIG_SKIP_FINANCE_WHEN_MATCH));
        BigDecimal realAmount = skipEnabled
            ? expectedAmount : expectedAmount.add(BigDecimal.ONE);
        variables.put("realAmount", realAmount);
        variables.put("expectedAmount", expectedAmount);
        cmd.setVariables(variables);
        return cmd;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 启动 commission_apply 流程并办理申请人首节点。
     *
     * @param handlerId 办理人 ID：系统自动发起（无登录上下文）时显式指定，人工发起传 null 走登录态
     */
    private void startWorkflow(CommissionApplication application, Long handlerId) {
        ApprovalStartCmd cmd = buildStartCmd(application);
        if (handlerId != null) {
            cmd.setHandler(String.valueOf(handlerId));
        }
        try {
            boolean ok = approvalPort.startAndCompleteFirst(BizType.COMMISSION, application.getId(), cmd);
            if (!ok) {
                throw new ServiceException("结佣审批流程发起失败");
            }
        } catch (Exception e) {
            log.error("[结佣] 流程发起异常：id={}", application.getId(), e);
            throw new ServiceException("结佣审批流程发起失败：{}", e.getMessage());
        }
        Long instanceId = approvalPort.instanceId(BizType.COMMISSION, application.getId());
        if (instanceId != null) {
            application.setProcessInstanceId(String.valueOf(instanceId));
            applicationMapper.updateById(application);
        }
    }

    /**
     * 总监节点办理完成后的联动（由 capp_finance 任务创建事件驱动）。
     * <p>
     * T-04 互斥网关 skip_condition 命中时直跳 capp_end，财务节点不创建，本方法不触发；
     * 仅在进入财务节点时执行：回填最近审批人/审批时间。
     * </p>
     * <p>监听器在总监 completeTask 的事务内同步执行；warm-flow 引擎在进入监听前已完成
     * 任务持久化。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void afterDirectorPassed(Long applicationId, Long operatorId) {
        CommissionApplication application = applicationMapper.selectById(applicationId);
        if (application == null) {
            log.warn("[结佣-总监通过联动] 申请单不存在，忽略：id={}", applicationId);
            return;
        }
        // 流程进入财务节点 = 总监节点已办理：回填最近审批人/审批时间（定向更新两列，避免触碰 current_node/version）
        if (application.getStatus() == ApplicationStatus.SUBMITTED && operatorId != null) {
            LocalDateTime approvedAt = LocalDateTime.now();
            applicationMapper.update(null, new LambdaUpdateWrapper<CommissionApplication>()
                .eq(CommissionApplication::getId, applicationId)
                .set(CommissionApplication::getApproverId, operatorId)
                .set(CommissionApplication::getApproveTime, approvedAt));
        }
        refreshCurrentNode(application);
    }

    private Long taskAtNode(Long applicationId, String nodeCode) {
        String current = approvalPort.currentNodeCode(BizType.COMMISSION, applicationId);
        return nodeCode.equals(current) ? approvalPort.currentTaskId(BizType.COMMISSION, applicationId) : null;
    }

    /** 从工作流回写当前节点（capp_director→DIRECTOR / capp_finance→FINANCE / 已结束→null）。
     * <p>只更新 current_node 列：事件监听器可能在嵌套 completeTask 内被触发，
     * 此时持有的实体已过期（状态/版本已被 finish 回调推进），整实体 updateById 会静默失败或回写脏状态。</p> */
    private void refreshCurrentNode(CommissionApplication application) {
        String nodeCode = approvalPort.currentNodeCode(BizType.COMMISSION, application.getId());
        String shortNode;
        if (NODE_DIRECTOR.equals(nodeCode)) {
            shortNode = "DIRECTOR";
        } else if (NODE_FINANCE.equals(nodeCode)) {
            shortNode = "FINANCE";
        } else {
            shortNode = null;
        }
        application.setCurrentNode(shortNode);
        applicationMapper.update(null, new LambdaUpdateWrapper<CommissionApplication>()
            .eq(CommissionApplication::getId, application.getId())
            .set(CommissionApplication::getCurrentNode, shortNode));
    }

    /**
     * 未审批明细（DRAFT/PENDING）随单冲销，释放业绩事实。
     * 注意：只更新明细，不回写申请单聚合——申请单的状态/聚合由调用方在自己持有的版本对象上更新，
     * 避免与调用方形成「一级缓存分叉 + @Version 乐观锁」导致的更新丢失。
     */
    private int reverseUnapprovedItems(Long applicationId, ReversedReason reason) {
        return itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
            .eq(CommissionItem::getApplicationId, applicationId)
            .in(CommissionItem::getStatus, ItemStatus.DRAFT, ItemStatus.PENDING)
            .set(CommissionItem::getStatus, ItemStatus.REVERSED)
            .set(CommissionItem::getReversedReason, reason));
    }

    /**
     * 作废已锁定单时冲销全部明细（含 APPROVED），释放业绩事实供重新发起。
     * 薪资域 findLocked 仅取 APPROVED 明细，冲销后该单不再计入工资。
     */
    private int reverseAllItems(Long applicationId) {
        return itemMapper.update(null, new LambdaUpdateWrapper<CommissionItem>()
            .eq(CommissionItem::getApplicationId, applicationId)
            .ne(CommissionItem::getStatus, ItemStatus.REVERSED)
            .set(CommissionItem::getStatus, ItemStatus.REVERSED)
            .set(CommissionItem::getReversedReason, ReversedReason.APPLICATION_CANCELLED));
    }

    private CommissionApplication requireSubmitted(Long applicationId) {
        CommissionApplication application = getApplication(applicationId);
        if (application.getStatus() != ApplicationStatus.SUBMITTED) {
            throw new ServiceException("仅审批中的单据可办理（当前：" + application.getStatus().getDesc() + "）");
        }
        return application;
    }

    private List<CommissionApplication> listActiveApplications(String period) {
        return applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
            .eq(CommissionApplication::getPeriod, period)
            // 退单冲减单（TD）是已终态的账务容器，不参与「活跃单」判定
            .and(w -> w.isNull(CommissionApplication::getApplyNo)
                .or().notLikeRight(CommissionApplication::getApplyNo, "TD"))
            .in(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED,
                ApplicationStatus.APPROVED, ApplicationStatus.LOCKED));
    }

    /**
     * 前端预检：该合同当月是否存在审批中的结佣申请单（SUBMITTED）。
     * <p>结佣申请按「合同 + 业绩归属月」粒度唯一，同期间同合同只允许一张在途单。
     *
     * @param period     业绩归属月
     * @param contractNo 合同号或订单号
     * @return true=存在在途申请单，前端应禁用提交
     */
    public boolean hasInFlightApplication(String period, String contractNo) {
        if (StringUtils.isBlank(period) || StringUtils.isBlank(contractNo)) {
            return false;
        }
        Long count = applicationMapper.selectCount(new LambdaQueryWrapper<CommissionApplication>()
            .eq(CommissionApplication::getPeriod, period)
            .and(w -> w.eq(CommissionApplication::getContractNo, contractNo)
                .or().eq(CommissionApplication::getOrderNo, contractNo))
            .eq(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED));
        return count != null && count > 0;
    }

    /**
     * 查询该合同同期最近一张活跃申请单，防重复结佣。
     * <p>
     * 同期互斥：同合同同期只允许一张活跃单；跨期补差走新申请单。
     */
    private CommissionApplication findActiveApplication(String period, String contractNo) {
        return applicationMapper.selectOne(new LambdaQueryWrapper<CommissionApplication>()
            .eq(StringUtils.isNotBlank(period), CommissionApplication::getPeriod, period)
            .and(w -> w.eq(CommissionApplication::getContractNo, contractNo)
                .or().eq(CommissionApplication::getOrderNo, contractNo))
            // 退单冲减单（TD）不参与「同期唯一活跃单」判定，避免退单月无法正常发起结佣
            .and(w -> w.isNull(CommissionApplication::getApplyNo)
                .or().notLikeRight(CommissionApplication::getApplyNo, "TD"))
            .in(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED,
                ApplicationStatus.APPROVED, ApplicationStatus.LOCKED)
            .orderByDesc(CommissionApplication::getCreateTime)
            .last("LIMIT 1"));
    }

    /**
     * 批量预查所有合同当期活跃申请单（P1 优化）。
     * <p>
     * 分片 IN 查询取所有输入合同号对应的活跃（SUBMITTED/APPROVED/LOCKED）申请单，
     * 按输入字符串（合同号或订单号）分别建 Map，doBatchApply 和 doApply 直接取值，
     * 避免逐合同查（N×3→N/500 次）。驳回/作废为终态，不参与幂等判断。
     * <p>
     * 同期互斥（2026-10）：同合同同期只允许一张活跃单，跨期补差走新申请单。
     * 同一合同多张单取最新一张（createTime DESC 排序后 putIfAbsent）。
     */
    private void loadApplicationsBatch(String period, Collection<String> contractNos, BatchApplyContext ctx) {
        if (contractNos.isEmpty()) {
            return;
        }
        // 同期互斥：按 period 过滤，同合同同期的活跃单参与幂等判断。
        // IN 键分片：勾选键集可达数千上万，整包 IN 会撑爆 SQL 文本，分片查询后合并
        List<CommissionApplication> all = new ArrayList<>();
        for (List<String> chunk : chunkKeys(contractNos)) {
            all.addAll(applicationMapper.selectList(new LambdaQueryWrapper<CommissionApplication>()
                .eq(StringUtils.isNotBlank(period), CommissionApplication::getPeriod, period)
                .and(w -> w.in(CommissionApplication::getContractNo, chunk)
                    .or().in(CommissionApplication::getOrderNo, chunk))
                .in(CommissionApplication::getStatus, ApplicationStatus.SUBMITTED,
                    ApplicationStatus.APPROVED, ApplicationStatus.LOCKED)));
        }
        // 跨分片合并后按 createTime DESC, id DESC 全局排序（下方 putIfAbsent 取最新依赖全局有序）
        all.sort((a, b) -> {
            int c = b.getCreateTime().compareTo(a.getCreateTime());
            return c != 0 ? c : Long.compare(b.getId(), a.getId());
        });
        // 按真实合同号/订单号分别建索引（同键取最新一张）
        Map<String, CommissionApplication> activeByContract = new HashMap<>();
        Map<String, CommissionApplication> activeByOrder = new HashMap<>();
        for (CommissionApplication app : all) {
            if (app.getContractNo() != null) {
                activeByContract.putIfAbsent(app.getContractNo(), app);
            }
            if (app.getOrderNo() != null) {
                activeByOrder.putIfAbsent(app.getOrderNo(), app);
            }
        }
        // 按输入字符串（可能是合同号或订单号）匹配到对应申请单
        for (String input : contractNos) {
            ctx.activeApps.put(input, activeByContract.getOrDefault(input, activeByOrder.get(input)));
        }
    }

    /**
     * 封账校验：CLOSED 期间结佣窗口关闭（§2.5），严禁系统自动放行。
     */
    private void checkPeriodOpen(String period, String action) {
        if (periodCloseQueryPort.isClosed(period)) {
            throw new ServiceException("[" + action + "] 期间 " + period + " 已封账，结佣窗口关闭；"
                + "如有实收未结，请以差额调整（DIFF）补发到未封账月份，或由总监解封后重走");
        }
    }

    /**
     * 由事实构建结佣明细（不折算；冻结 contractNo/employee/dept/bizType/roleType）。
     * <p>
     * period 强制 = 申请单期间：薪资域 findLocked 按 {@code CommissionItem.period} 取数，
     * 明细绑定的可能是早于申请单月份的新签事实（跨月），明细期间必须与申请单一致。
     *
     * @param commissionAmount 结佣金额 = 绑定新签事实当前金额（调整后）
     */
    private CommissionItem buildItem(CommissionApplication application, PerformanceFactSummaryDTO fact,
                                     BigDecimal commissionAmount) {
        CommissionItem item = new CommissionItem();
        item.setApplicationId(application.getId());
        item.setPerformanceFactId(fact.getFactId());
        item.setFactType(fact.getFactType());
        item.setContractNo(application.getContractNo());
        // 冻结事实展示快照：工资明细/导出直接取本表，免跨域 JOIN 事实表。
        // 订单号以申请单为准（建单时快照自实收事实=真实订单号）；新签事实 order_no 在
        // 「贝壳新签 order_no 误填成合同号」退化场景是脏值（=合同号），不能直接用
        item.setOrderNo(application.getOrderNo() != null ? application.getOrderNo() : fact.getOrderNo());
        item.setBusinessDate(fact.getBusinessDate());
        item.setPropertyAddress(fact.getPropertyAddress());
        item.setShareRatio(fact.getShareRatio());
        item.setEmployeeCode(fact.getEmployeeCode());
        item.setRoleName(fact.getRoleName());
        item.setSourceKey(fact.getSourceKey());
        item.setBatchId(fact.getBatchId());
        item.setSource(fact.getSource() != null ? fact.getSource() : "IMPORT");
        item.setReceivedApplyId(fact.getReceivedApplyId());
        item.setPeriod(application.getPeriod());
        item.setEmployeeId(fact.getEmployeeId());
        item.setDeptId(fact.getDeptId());
        item.setBizType(fact.getBizType());
        item.setRoleType(fact.getRoleType());
        item.setAmount(commissionAmount);
        item.setStatus(ItemStatus.DRAFT);
        item.setOriginReversed(false);
        return item;
    }

    /** 事实金额合计 */
    private BigDecimal sumAmounts(List<PerformanceFactSummaryDTO> facts) {
        return facts.stream()
            .map(PerformanceFactSummaryDTO::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 实收覆盖校验（2026-10-31，2026-11-03 修正为同向、同已确认口径）：待结佣新签必须已被
     * 同方向、已确认的实收覆盖。
     * <p>
     * 正负分别比较：正新签要求正向实收 ≥ 正向新签（到账足够才结佣）；负新签（退单红冲）要求
     * 负向实收 ≤ 负向新签（退款到账足够才冲减），避免 0 实收放过负向结佣。
     * <p>
     * <b>不能再用「全部期间、正负混同的实收净额」</b>：7 月退单时，6 月 +990 到账、7 月 -990
     * 退款、8 月 +165 待审会合计成 +165，与本期 -701.26 的负新签比较必然判为「退款到账不足」，
     * 导致负向结佣单永远发不出去（2026-11-03 本地 TGCF2606071055 复现）。
     * 同样，未审批通过的实收行不计入（只有已 APPROVED 或导入即确认的行算到账）。
     * <p>
     * 业绩冲正扣减（MANUAL_OFFSET）例外：该操作生成的是「负数新签事实」，实收侧则通过
     * supersede 把原正向行同额调低（不会产生负向实收行）。因此这类负数事实不能按退单口径
     * 要求负向实收到账，而应从正向新签基数中直接扣除后再与正向实收比较，否则冲正扣减后
     * 永远提示「退款到账不足」或「实收小于新签」而无法结佣。
     *
     * @param itemFacts     本次待结佣新签事实
     * @param receivedFacts 该订单/合同 ACTIVE 实收事实
     * @param bizKey        合同号/订单号（提示文案用）
     */
    private void assertReceivedCoversExpect(List<PerformanceFactSummaryDTO> itemFacts,
                                            List<PerformanceFactSummaryDTO> receivedFacts,
                                            String bizKey) {
        BigDecimal positiveExpect = BigDecimal.ZERO;
        BigDecimal negativeExpect = BigDecimal.ZERO;
        BigDecimal manualOffsetDeduction = BigDecimal.ZERO;
        for (PerformanceFactSummaryDTO fact : itemFacts) {
            if (fact.getAmount() == null) {
                continue;
            }
            if (fact.getAmount().signum() > 0) {
                positiveExpect = positiveExpect.add(fact.getAmount());
            } else if (fact.getAmount().signum() < 0) {
                if (isManualOffsetDeduction(fact)) {
                    manualOffsetDeduction = manualOffsetDeduction.add(fact.getAmount().abs());
                } else {
                    negativeExpect = negativeExpect.add(fact.getAmount());
                }
            }
        }
        // 冲正扣减已由实收联动同额下调正向实收，故等价于把正向新签基数同步调低
        BigDecimal effectivePositiveExpect = positiveExpect.subtract(manualOffsetDeduction);
        BigDecimal positiveReceived = BigDecimal.ZERO;
        BigDecimal negativeReceived = BigDecimal.ZERO;
        for (PerformanceFactSummaryDTO fact : receivedFacts) {
            // 与 §3.2 同口径：有实收单的须已 APPROVED；无单据的历史导入行（有批次）视为已确认
            boolean confirmed = fact.getReceivedApplyId() != null
                ? "APPROVED".equals(fact.getReceivedStatus())
                : fact.getBatchId() != null;
            if (!confirmed || fact.getAmount() == null) {
                continue;
            }
            if (fact.getAmount().signum() > 0) {
                positiveReceived = positiveReceived.add(fact.getAmount());
            } else if (fact.getAmount().signum() < 0) {
                negativeReceived = negativeReceived.add(fact.getAmount());
            }
        }
        if (effectivePositiveExpect.signum() > 0 && positiveReceived.compareTo(effectivePositiveExpect) < 0) {
            throw new ServiceException("合同/订单 " + bizKey + " 实收合计 " + positiveReceived.toPlainString()
                + " 小于待结佣新签合计 " + effectivePositiveExpect.toPlainString()
                + "，暂不能发起结佣（实收到账覆盖新签后方可结佣）");
        }
        if (negativeExpect.signum() < 0 && negativeReceived.compareTo(negativeExpect) > 0) {
            throw new ServiceException("合同/订单 " + bizKey + " 退款到账合计 " + negativeReceived.toPlainString()
                + " 未达到待冲减新签合计 " + negativeExpect.toPlainString()
                + "，暂不能发起结佣（退款到账后方可结佣）");
        }
    }

    /**
     * 是否为业绩冲正扣减（MANUAL_OFFSET）生成的负数新签事实。
     * <p>
     * 该事实由冲正执行端以源事实 source_key 追加 {@code |MANUAL-OFFSET-} 标记生成；
     * 实收侧同步走 supersede 下调正向行，不会产生负向实收事实。
     */
    private boolean isManualOffsetDeduction(PerformanceFactSummaryDTO fact) {
        return fact.getAmount() != null
            && fact.getAmount().signum() < 0
            && fact.getSourceKey() != null
            && fact.getSourceKey().contains("|MANUAL-OFFSET-");
    }

    private Set<String> currentRoles() {
        try {
            if (LoginHelper.isLogin() && LoginHelper.getLoginUser() != null) {
                Set<String> roles = LoginHelper.getLoginUser().getRolePermission();
                if (LoginHelper.isSuperAdmin()) {
                    roles = roles == null ? new HashSet<>() : new HashSet<>(roles);
                    roles.add("director");
                }
                return roles == null ? Set.of() : roles;
            }
        } catch (Exception e) {
            log.debug("[结佣] 无登录上下文：{}", e.getMessage());
        }
        return Set.of();
    }

    /**
     * 当前登录用户可见的审批节点短码集合（列表数据隔离用）：
     * 财务角色 → FINANCE，总监角色 → DIRECTOR，可兼有；无审批角色返回空集。
     * 超管不经过此判定（调用方直接放行全部）。
     */
    private Set<String> currentApprovalNodes() {
        Set<String> roles = currentRoles();
        Set<String> nodes = new HashSet<>();
        if (roles.contains("finance")) {
            nodes.add("FINANCE");
        }
        if (roles.contains(ROLE_DIRECTOR)) {
            nodes.add("DIRECTOR");
        }
        return nodes;
    }

    private Long parseHandlerId(String handler) {
        if (StringUtils.isBlank(handler)) {
            return null;
        }
        try {
            return Long.valueOf(handler.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 认领当前节点待办（拥有当前节点角色但不在授权快照时，如事后补赋总监/财务角色）。
     * <p>认领成功后前端重新拉取本人待办即可打开审批弹窗。
     */
    public boolean claim(Long id) {
        CommissionApplication app = applicationMapper.selectById(id);
        if (app == null) {
            throw new ServiceException("结佣申请单不存在：" + id);
        }
        return approvalPort.claim(BizType.COMMISSION, id);
    }
}
