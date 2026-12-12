package com.panjia.commission.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.stp.StpUtil;
import com.panjia.commission.domain.CommissionApplication;
import com.panjia.commission.domain.bo.CommissionApplyCreateBo;
import com.panjia.commission.domain.bo.CommissionApplyBo;
import com.panjia.commission.domain.bo.CommissionBatchApproveBo;
import com.panjia.commission.domain.vo.CommissionBatchResultVo;
import com.panjia.commission.service.CommissionApplicationService;
import com.panjia.contracts.port.ApprovalAction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 结佣申请单管理（按合同发起 / 提交 / 审批锁定）。
 * <p>
 * 申请单粒度 = 合同 + 月：确认"该合同本月实收业绩可以进入工资"并审批锁定；
 * 锁定的结果不随上游业绩变动而变动。
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/commission/apply")
public class CommissionApplyController extends BaseController {

    private final CommissionApplicationService applicationService;

    /**
     * 分页查询申请单列表。
     *
     * @param query     筛选条件
     * @param pageQuery 分页参数
     * @return 申请单分页
     */
    @SaCheckPermission("commission:apply:list")
    @GetMapping("/list")
    public R<PageResult<CommissionApplication>> list(CommissionApplyBo query, PageQuery pageQuery) {
        return R.ok(applicationService.listApplications(query, pageQuery));
    }

    /**
     * 按「合同」维度分页查询结佣申请（列表页合同维度展示用，含未发起合同）。
     *
     * @param query     筛选条件
     * @param pageQuery 分页参数
     * @return 合同维度分页
     */
    @SaCheckPermission("commission:apply:list")
    @GetMapping("/contract-list")
    public R<PageResult<com.panjia.commission.domain.vo.CommissionContractVo>> contractList(CommissionApplyBo query,
                                                                                      PageQuery pageQuery) {
        return R.ok(applicationService.listContracts(query, pageQuery));
    }

    /** 有结佣申请单的期间（倒序），供前端默认选中最新有数据期间 */
    @SaCheckPermission("commission:apply:list")
    @GetMapping("/periods")
    public R<java.util.List<String>> listPeriods() {
        return R.ok(applicationService.listPeriods());
    }

    /**
     * 结佣发起页：查可发起合同（实收审批通过 + 未被结佣）。
     * 不限结佣期间，只按关键字/门店/员工/类型过滤。
     */
    @SaCheckPermission("commission:apply:list")
    @GetMapping("/available-contracts")
    public R<PageResult<com.panjia.commission.domain.vo.CommissionContractVo>> availableContracts(CommissionApplyBo query,
                                                                                                  PageQuery pageQuery) {
        PageResult<com.panjia.commission.domain.vo.CommissionContractVo> result =
            applicationService.listAvailableContracts(query, pageQuery);
        // 无实收调整按钮权限时不下发任何实收相关字段，避免绕过前端直接拿到实收数据
        if (!StpUtil.hasPermission("perf:received:adjust:add")) {
            result.getRows().forEach(row -> {
                row.setReceivedAmount(null);
                row.setReceivedPositiveAmount(null);
                row.setReceivedNegativeAmount(null);
                row.setReceivedNetAmount(null);
                row.setOriginalReceivedAmount(null);
                row.setReceivedAmountAdjusted(null);
                row.setReceivedWindowStart(null);
                row.setReceivedWindowEnd(null);
                row.setReceivedDirection(null);
                row.setReceivedExcludePeriods(null);
                row.setReceivedStatus(null);
            });
        }
        return R.ok(result);
    }

    /**
     * 按合同/订单跨期间查询结佣明细（列表未选期间时合并行的详情）。
     * <p>合并该合同全部期间申请单（含退单冲减单）的明细，每行带期间逐笔展示。
     */
    @SaCheckPermission("commission:apply:query")
    @GetMapping("/contract-detail")
    public R<Map<String, Object>> getContractDetail(
        @RequestParam(required = false) String contractNo,
        @RequestParam(required = false) String orderNo) {
        return R.ok(applicationService.getContractDetail(contractNo, orderNo));
    }

    /**
     * 申请单详情（含明细）。
     *
     * @param id 申请单 ID
     * @return 申请单 + 明细
     */
    @SaCheckPermission("commission:apply:query")
    @GetMapping("/{id}")
    public R<Map<String, Object>> getInfo(@PathVariable Long id) {
        CommissionApplication application = applicationService.getApplication(id);
        List<com.panjia.commission.domain.vo.CommissionItemDetailVo> items = applicationService.listItemDetails(id);
        return R.ok(Map.of("application", application, "items", items));
    }

    /** 按申请单 ID 查流程实例 ID（供前端「业务明细直批」绕过 workflow:instance:query 权限） */
    @SaCheckPermission("commission:apply:query")
    @GetMapping("/{id}/instance")
    public R<Map<String, Object>> getInstance(@PathVariable Long id) {
        return R.ok(Map.of("instanceId", applicationService.getInstanceId(id)));
    }

    /**
     * 发起结佣（订单 + 月）：一次操作完成发起并提交审批，直接进入审批流。
     * <p>
     * 列表行同时携带合同号与订单号：以订单号为准精确装载该订单事实，同合同多订单互不串单；
     * orderNo 为空（历史入口）时退合同号口径，由服务端多订单防串单校验兜底。
     * <p>
     * 幂等：该订单当月已有 SUBMITTED/APPROVED/LOCKED 单时拒绝；
     * 驳回/作废为终态（明细已冲销、事实已释放），重新发起直接新建单；
     * 已审批/锁定拒绝，不再支持变更。
     *
     * @param dto 发起条件（期间 + 合同号 + 可选订单号）
     * @return 本次生成的结佣申请单（该合同/订单未结佣新签合并成一张；全部退单净额为 0 时为空）
     */
    @SaCheckPermission("commission:apply:add")
    @Log(title = "结佣申请单", businessType = BusinessType.INSERT)
    @PostMapping
    public R<List<CommissionApplication>> add(@Validated @RequestBody CommissionApplyCreateBo dto) {
        List<CommissionApplication> applications = applicationService.applyMerged(
            dto.getPeriod(), dto.getContractNo(), dto.getOrderNo(), LoginHelper.getUserId());
        if (applications.isEmpty()) {
            return R.ok("该合同/订单新签已全额退单（净额为 0），无需结佣", applications);
        }
        return R.ok("发起成功", applications);
    }

    /**
     * 按合同号批量发起结佣（CompletableFuture 挂起等待，线程池逐张发起+提交）。
     * <p>去重合同号，已有未完结单的跳过；驳回/作废为终态，重新发起直接新建单。前端设 5 分钟超时 + loading。
     *
     * @param request 批量发起请求（period + contractNos）
     * @return 批量发起结果
     */
    @SaCheckPermission("commission:apply:add")
    @Log(title = "结佣批量发起", businessType = BusinessType.INSERT)
    @PostMapping("/batch-apply-by-contract")
    public CompletableFuture<R<CommissionBatchResultVo>> batchApplyByContract(@RequestBody CommissionBatchApproveBo request) {
        return applicationService.batchApplyByContract(
                request.getPeriod(), request.getContractNos(), LoginHelper.getUserId())
            .thenApply(result -> R.ok(
                "批量发起完成：成功 " + result.getSuccess() + " 个合同（共生成 "
                    + result.getGeneratedApplications() + " 张结佣单），跳过 " + result.getSkipped()
                    + " 个，失败 " + result.getFailed() + " 个",
                result))
            .exceptionally(ex -> {
                log.error("[结佣批量发起] 异步处理异常", ex);
                return R.fail("批量发起处理异常：" + ex.getCause().getMessage());
            });
    }

    /**
     * 按合同号批量审批（CompletableFuture 挂起等待，线程池逐单办理当前待办节点）。
     * <p>去重合同号，非 SUBMITTED 或无待办任务的跳过。前端设 5 分钟超时 + loading。
     *
     * @param request 批量审批请求（period + contractNos）
     * @return 批量审批结果
     */
    @SaCheckPermission("commission:apply:batch")
    @Log(title = "结佣批量审批", businessType = BusinessType.UPDATE)
    @PostMapping("/batch-approve-by-contract")
    public CompletableFuture<R<CommissionBatchResultVo>> batchApproveByContract(@RequestBody CommissionBatchApproveBo request) {
        return applicationService.batchApproveByContract(
                request.getPeriod(), request.getContractNos(), LoginHelper.getUserId())
            .thenApply(result -> R.ok(
                "批量审批完成：成功 " + result.getSuccess() + " 个，跳过 " + result.getSkipped()
                    + " 个，失败 " + result.getFailed() + " 个",
                result))
            .exceptionally(ex -> {
                log.error("[结佣批量审批] 异步处理异常", ex);
                return R.fail("批量审批处理异常：" + ex.getCause().getMessage());
            });
    }

    /**
     * 作废申请单：SUBMITTED/REJECTED/LOCKED 可作废。
     * 未锁定单冲销未审批明细；已锁定单冲销全部明细（含 APPROVED），释放事实供重新发起，
     * 作废后不计入工资，重新发起按发起日生成当月结佣记录。
     *
     * @param id 申请单 ID
     * @return 操作结果
     */
    @SaCheckPermission("commission:apply:cancel")
    @Log(title = "结佣申请单作废", businessType = BusinessType.UPDATE)
    @PostMapping("/{id}/cancel")
    public R<Void> cancel(@PathVariable Long id) {
        applicationService.cancel(id, LoginHelper.getUserId());
        return R.ok();
    }

    /**
     * 业务明细直接审批（双入口 §三）：从结佣申请单详情页直接审批，与「我的待办」共用同一审批服务。
     * <p>设计文档 §3.3 三条底线：
     * <ol>
     *   <li>调用同一 {@link CommissionApplicationService#approve} 方法，留痕一致；</li>
     *   <li>服务端鉴权由 {@code completeTaskAsLoginUser} 走流程引擎原生权限校验；</li>
     *   <li>非当前节点审批人 → 服务端拒绝（前端隐藏按钮 ≠ 安全）。</li>
     * </ol>
     *
     * @param id     申请单 ID
     * @param action 审批动作（PASS / REJECT）
     * @param comment 审批意见（可选，留空时按节点+动作给默认值）
     */
    @SaCheckPermission("commission:apply:approve")
    @Log(title = "结佣申请单审批", businessType = BusinessType.UPDATE)
    @PostMapping("/{id}/approve")
    public R<Void> approve(@PathVariable Long id,
                           @RequestParam ApprovalAction action,
                           @RequestParam(required = false) String comment) {
        applicationService.approve(id, action, comment);
        return R.ok();
    }

    /**
     * 前端预检：指定合同当月是否存在审批中的结佣申请单（SUBMITTED）。
     * <p>结佣申请按「合同 + 月」粒度唯一，前端单行提交/批量发起前调用，
     * 存在在途单时禁用对应合同的提交入口。
     *
     * @param period     业绩归属月
     * @param contractNo 合同号或订单号
     */
    @SaCheckPermission("commission:apply:list")
    @GetMapping("/in-flight-check")
    public R<Boolean> checkInFlight(@RequestParam String period,
                                    @RequestParam String contractNo) {
        return R.ok(applicationService.hasInFlightApplication(period, contractNo));
    }

    /**
     * 认领当前节点待办（拥有当前节点角色但不在授权快照时，如事后补赋总监/财务角色）。
     */
    @SaCheckPermission("commission:apply:list")
    @Log(title = "结佣申请任务认领", businessType = BusinessType.UPDATE)
    @PostMapping("/{id}/claim")
    public R<Boolean> claim(@PathVariable Long id) {
        return applicationService.claim(id)
            ? R.ok("认领成功", true)
            : R.fail("该申请单当前无待办，或您不具备当前节点所需角色", false);
    }
}
