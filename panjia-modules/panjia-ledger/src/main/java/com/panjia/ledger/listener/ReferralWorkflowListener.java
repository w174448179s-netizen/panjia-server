package com.panjia.ledger.listener;

import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.event.ApprovalEvent;
import com.panjia.ledger.service.ReferralService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 老客户推荐奖审批回调（flowCode = referral_apply / referral_void）。
 * <p>推荐奖：finish → 支付节点已到则为 APPROVED（待转账），否则 WAIT_PAY_NODE（待系统推送）；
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
}
