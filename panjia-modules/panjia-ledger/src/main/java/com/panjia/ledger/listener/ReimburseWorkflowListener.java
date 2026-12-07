package com.panjia.ledger.listener;

import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.event.ApprovalEvent;
import com.panjia.contracts.event.ApprovalTaskEvent;
import com.panjia.ledger.service.ReimburseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 报销审批回调（flowCode = reimb_apply / reimb_void）。
 * <p>报销：finish → APPROVED（等待出纳转账）；驳回 → REJECTED。
 * 作废：finish → VOIDED 并回冲成本；驳回 → 恢复作废前状态。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReimburseWorkflowListener {

    private final ReimburseService reimburseService;

    @EventListener(condition = "#approvalEvent.bizType == '" + BizType.REIMBURSE + "'")
    public void onApplyEvent(ApprovalEvent approvalEvent) {
        Long applyId = approvalEvent.getBizId();
        if (applyId == null) {
            log.warn("[报销工作流] bizId 为空，跳过：{}", approvalEvent);
            return;
        }
        Map<String, Object> params = approvalEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        String message = params == null || params.get("message") == null ? null : params.get("message").toString();
        try {
            reimburseService.handleApplyEvent(applyId, approvalEvent.getStatus(), handler, message);
        } catch (Exception e) {
            log.error("[报销工作流] 回调处理失败：applyId={}, event={}", applyId, approvalEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("报销工作流回调失败：applyId=" + applyId, e);
        }
    }

    @EventListener(condition = "#approvalEvent.bizType == '" + BizType.REIMBURSE_VOID + "'")
    public void onVoidEvent(ApprovalEvent approvalEvent) {
        Long applyId = approvalEvent.getBizId();
        if (applyId == null) {
            log.warn("[报销作废工作流] bizId 为空，跳过：{}", approvalEvent);
            return;
        }
        Map<String, Object> params = approvalEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        String message = params == null || params.get("message") == null ? null : params.get("message").toString();
        try {
            reimburseService.handleVoidEvent(applyId, approvalEvent.getStatus(), handler, message);
        } catch (Exception e) {
            log.error("[报销作废工作流] 回调处理失败：applyId={}, event={}", applyId, approvalEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("报销作废工作流回调失败：applyId=" + applyId, e);
        }
    }

    /** 总监审核通过后生成出纳转账任务：置为“审核通过（待转账）”。 */
    @EventListener(condition = "#approvalTaskEvent.bizType == '" + BizType.REIMBURSE
        + "' && #approvalTaskEvent.nodeCode == 'rbi_cashier'")
    public void onCashierTaskCreated(ApprovalTaskEvent approvalTaskEvent) {
        Long applyId = approvalTaskEvent.getBizId();
        if (applyId == null) {
            log.warn("[报销工作流] 出纳任务 bizId 为空，跳过：{}", approvalTaskEvent);
            return;
        }
        Map<String, Object> params = approvalTaskEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        try {
            reimburseService.handleCashierTaskCreated(applyId, handler);
        } catch (Exception e) {
            log.error("[报销工作流] 出纳任务回调失败：applyId={}, event={}", applyId, approvalTaskEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("报销工作流出纳任务回调失败：applyId=" + applyId, e);
        }
    }
}
