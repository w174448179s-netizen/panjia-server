package com.panjia.ledger.listener;

import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.event.ApprovalEvent;
import com.panjia.contracts.event.ApprovalTaskEvent;
import com.panjia.ledger.service.ReferralService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 老客户推荐奖审批回调（flowCode = referral_apply / referral_void）。
 * <p>推荐奖：总监审核通过 → WAIT_PAY_NODE（待支付节点），支付节点到达后系统办理并进入出纳转账（APPROVED）；
 * 驳回 → REJECTED。作废：finish → VOIDED 并回冲已落账收支；驳回 → 恢复作废前状态。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReferralWorkflowListener {

    private final ReferralService referralService;

    @EventListener(condition = "#approvalEvent.bizType == '" + BizType.REFERRAL + "'")
    public void onApplyEvent(ApprovalEvent approvalEvent) {
        Long applyId = approvalEvent.getBizId();
        if (applyId == null) {
            log.warn("[推荐奖工作流] bizId 为空，跳过：{}", approvalEvent);
            return;
        }
        Map<String, Object> params = approvalEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        String message = params == null || params.get("message") == null ? null : params.get("message").toString();
        try {
            referralService.handleApplyEvent(applyId, approvalEvent.getStatus(), handler, message);
        } catch (Exception e) {
            log.error("[推荐奖工作流] 回调处理失败：applyId={}, event={}", applyId, approvalEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("推荐奖工作流回调失败：applyId=" + applyId, e);
        }
    }

    @EventListener(condition = "#approvalEvent.bizType == '" + BizType.REFERRAL_VOID + "'")
    public void onVoidEvent(ApprovalEvent approvalEvent) {
        Long applyId = approvalEvent.getBizId();
        if (applyId == null) {
            log.warn("[推荐奖作废工作流] bizId 为空，跳过：{}", approvalEvent);
            return;
        }
        Map<String, Object> params = approvalEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        String message = params == null || params.get("message") == null ? null : params.get("message").toString();
        try {
            referralService.handleVoidEvent(applyId, approvalEvent.getStatus(), handler, message);
        } catch (Exception e) {
            log.error("[推荐奖作废工作流] 回调处理失败：applyId={}, event={}", applyId, approvalEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("推荐奖作废工作流回调失败：applyId=" + applyId, e);
        }
    }

    /** 总监审核通过后进入支付节点等待：记录审核人，置为待支付节点。 */
    @EventListener(condition = "#approvalTaskEvent.bizType == '" + BizType.REFERRAL
        + "' && #approvalTaskEvent.nodeCode == 'rfa_paynode'")
    public void onPayNodeTaskCreated(ApprovalTaskEvent approvalTaskEvent) {
        Long applyId = approvalTaskEvent.getBizId();
        if (applyId == null) {
            log.warn("[推荐奖工作流] 支付节点任务 bizId 为空，跳过：{}", approvalTaskEvent);
            return;
        }
        Map<String, Object> params = approvalTaskEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        try {
            referralService.handlePayNodeTaskCreated(applyId, handler);
        } catch (Exception e) {
            log.error("[推荐奖工作流] 支付节点任务回调失败：applyId={}, event={}", applyId, approvalTaskEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("推荐奖工作流支付节点回调失败：applyId=" + applyId, e);
        }
    }

    /** 总监审核通过后生成出纳转账任务：置为待转账。 */
    @EventListener(condition = "#approvalTaskEvent.bizType == '" + BizType.REFERRAL
        + "' && #approvalTaskEvent.nodeCode == 'rfa_cashier'")
    public void onCashierTaskCreated(ApprovalTaskEvent approvalTaskEvent) {
        Long applyId = approvalTaskEvent.getBizId();
        if (applyId == null) {
            log.warn("[推荐奖工作流] 出纳任务 bizId 为空，跳过：{}", approvalTaskEvent);
            return;
        }
        try {
            referralService.handleCashierTaskCreated(applyId, null);
        } catch (Exception e) {
            log.error("[推荐奖工作流] 出纳任务回调失败：applyId={}, event={}", applyId, approvalTaskEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("推荐奖工作流出纳任务回调失败：applyId=" + applyId, e);
        }
    }
}
