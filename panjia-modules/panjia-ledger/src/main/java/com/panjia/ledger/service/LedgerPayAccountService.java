package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.panjia.ledger.domain.LedgerPayAccount;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.dto.LedgerPayAccountVO;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.LedgerPayAccountMapper;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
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
