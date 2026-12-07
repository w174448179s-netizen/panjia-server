package com.panjia.ledger.listener;

import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.event.ApprovalEvent;
import com.panjia.ledger.service.LedgerCheckService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 收支核对审批回调（flowCode = ledger_check）。
 * <p>出纳核对提交 → 总监审核：finish → APPROVED 并补齐部门收支成本；驳回 → REJECTED。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LedgerCheckWorkflowListener {

    private final LedgerCheckService ledgerCheckService;

    @EventListener(condition = "#approvalEvent.bizType == '" + BizType.LEDGER_CHECK + "'")
    public void onCheckEvent(ApprovalEvent approvalEvent) {
        Long checkId = approvalEvent.getBizId();
        if (checkId == null) {
            log.warn("[收支核对工作流] bizId 为空，跳过：{}", approvalEvent);
            return;
        }
        Map<String, Object> params = approvalEvent.getParams();
        String handler = params == null || params.get("handler") == null ? null : params.get("handler").toString();
        String message = params == null || params.get("message") == null ? null : params.get("message").toString();
        try {
            ledgerCheckService.handleWorkflowEvent(checkId, approvalEvent.getStatus(), handler, message);
        } catch (Exception e) {
            log.error("[收支核对工作流] 回调处理失败：checkId={}, event={}", checkId, approvalEvent, e);
            if (e instanceof ServiceException serviceException) {
                throw serviceException;
            }
            throw new IllegalStateException("收支核对工作流回调失败：checkId=" + checkId, e);
        }
    }
}
