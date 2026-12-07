package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.panjia.ledger.domain.LedgerPayAccount;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.dto.LedgerPayAccountVO;
import com.panjia.ledger.dto.ReimbursePayAccountVO;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.LedgerPayAccountMapper;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 付款账户配置维护（总监审核时可选的门店公户 / 建行私卡）。
 */
@Service
@RequiredArgsConstructor
public class LedgerPayAccountService {

    private final LedgerPayAccountMapper payAccountMapper;
    private final LedgerEntryMapper ledgerEntryMapper;

    public List<LedgerPayAccountVO> list() {
        Map<Long, String> deptNames = ledgerEntryMapper.selectActiveDepts().stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));
        return payAccountMapper.selectList(new LambdaQueryWrapper<LedgerPayAccount>()
                .orderByAsc(LedgerPayAccount::getSortOrder)
                .orderByAsc(LedgerPayAccount::getId))
            .stream()
            .map(account -> {
                LedgerPayAccountVO vo = new LedgerPayAccountVO();
                BeanUtils.copyProperties(account, vo);
                vo.setDeptName(account.getDeptId() == null ? null : deptNames.get(account.getDeptId()));
                return vo;
            })
            .toList();
    }

    /**
     * 总监审核可选付款账户：门店公户（按申请门店自动带出默认项）+ 建行私卡。
     */
    public List<ReimbursePayAccountVO> selectableAccounts(Long applyDeptId) {
        List<LedgerPayAccount> accounts = payAccountMapper.selectList(new LambdaQueryWrapper<LedgerPayAccount>()
            .eq(LedgerPayAccount::getStatus, "0")
            .orderByAsc(LedgerPayAccount::getSortOrder)
            .orderByAsc(LedgerPayAccount::getId));
        Long defaultDeptId = resolvePayAccountDeptId(applyDeptId, accounts);
        List<ReimbursePayAccountVO> result = new ArrayList<>(accounts.size());
        boolean defaultAssigned = false;
        for (LedgerPayAccount account : accounts) {
            ReimbursePayAccountVO vo = new ReimbursePayAccountVO();
            vo.setId(account.getId());
            vo.setAccountType(account.getAccountType());
            vo.setAccountName(account.getAccountName());
            boolean isDefault = !defaultAssigned && defaultDeptId != null
                && defaultDeptId.equals(account.getDeptId());
            vo.setDefaultAccount(isDefault);
            defaultAssigned = defaultAssigned || isDefault;
            result.add(vo);
        }
        return result;
    }

    /**
     * 按申请门店 + 账户类型解析具体付款账户名称。
     * <p>用于历史单据只记录了账户类型、未记录具体账户名称时的展示兜底：
     * 对公账户取该门店默认公户；建行私卡取建行私卡账户。</p>
     */
    public String resolveAccountName(Long applyDeptId, String accountType) {
        if (StringUtils.isBlank(accountType)) {
            return null;
        }
        List<ReimbursePayAccountVO> accounts = selectableAccounts(applyDeptId);
        for (ReimbursePayAccountVO account : accounts) {
            if (accountType.equals(account.getAccountType())
                && Boolean.TRUE.equals(account.getDefaultAccount())) {
                return account.getAccountName();
            }
        }
        for (ReimbursePayAccountVO account : accounts) {
            if (accountType.equals(account.getAccountType())) {
                return account.getAccountName();
            }
        }
        return null;
    }

    /**
     * 校验并返回可用付款账户；供总监审核保存时使用。
     */
    public LedgerPayAccount requireEnabledAccount(Long payAccountId) {
        if (payAccountId == null) {
            throw new ServiceException("请选择付款账户");
        }
        LedgerPayAccount account = payAccountMapper.selectById(payAccountId);
        if (account == null || !"0".equals(account.getStatus())) {
            throw new ServiceException("付款账户不存在或已停用");
        }
        return account;
    }

    /** 从申请部门向上查找已配置付款账户的门店部门 */
    private Long resolvePayAccountDeptId(Long deptId, List<LedgerPayAccount> accounts) {
        if (deptId == null) {
            return null;
        }
        Set<Long> configured = accounts.stream()
            .map(LedgerPayAccount::getDeptId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (configured.isEmpty()) {
            return null;
        }
        Map<Long, Long> parents = ledgerEntryMapper.selectActiveDepts().stream()
            .filter(d -> d.getParentId() != null)
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getParentId, (a, b) -> a));
        Long current = deptId;
        int guard = 0;
        while (current != null && guard++ < 10) {
            if (configured.contains(current)) {
                return current;
            }
            current = parents.get(current);
        }
        return null;
    }

    @Transactional(rollbackFor = Exception.class)
    public Long create(LedgerPayAccount bo) {
        normalizeAndValidate(bo);
        bo.setId(null);
        bo.setStatus(StringUtils.isBlank(bo.getStatus()) ? "0" : bo.getStatus());
        bo.setSortOrder(bo.getSortOrder() == null ? 0 : bo.getSortOrder());
        bo.setCreateTime(LocalDateTime.now());
        bo.setUpdateTime(LocalDateTime.now());
        payAccountMapper.insert(bo);
        return bo.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(LedgerPayAccount bo) {
        if (bo.getId() == null) {
            throw new ServiceException("付款账户ID不能为空");
        }
        if (payAccountMapper.selectById(bo.getId()) == null) {
            throw new ServiceException("付款账户不存在");
        }
        normalizeAndValidate(bo);
        bo.setUpdateTime(LocalDateTime.now());
        bo.setCreateTime(null);
        payAccountMapper.updateById(bo);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        if (id == null || payAccountMapper.selectById(id) == null) {
            throw new ServiceException("付款账户不存在");
        }
        payAccountMapper.deleteById(id);
    }

    private void normalizeAndValidate(LedgerPayAccount bo) {
        String name = StringUtils.trimToNull(bo.getAccountName());
        if (name == null) {
            throw new ServiceException("付款账户名称不能为空");
        }
        bo.setAccountName(name);
        String type = StringUtils.trimToNull(bo.getAccountType());
        if (!LedgerPayAccount.TYPE_CORP.equals(type) && !LedgerPayAccount.TYPE_CCB.equals(type)) {
            throw new ServiceException("付款账户类型不正确");
        }
        bo.setAccountType(type);
        Long duplicate = payAccountMapper.selectCount(new LambdaQueryWrapper<LedgerPayAccount>()
            .eq(LedgerPayAccount::getAccountName, name)
            .ne(bo.getId() != null, LedgerPayAccount::getId, bo.getId()));
        if (duplicate != null && duplicate > 0) {
            throw new ServiceException("付款账户名称已存在");
        }
        if (bo.getDeptId() != null) {
            Long deptUsed = payAccountMapper.selectCount(new LambdaQueryWrapper<LedgerPayAccount>()
                .eq(LedgerPayAccount::getDeptId, bo.getDeptId())
                .ne(bo.getId() != null, LedgerPayAccount::getId, bo.getId()));
            if (deptUsed != null && deptUsed > 0) {
                throw new ServiceException("该门店已配置付款账户，请直接编辑原账户");
            }
        }
    }
}
