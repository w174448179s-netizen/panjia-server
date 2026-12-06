package com.panjia.ledger.service;

import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.ledger.dto.DailyFundVO;
import com.panjia.ledger.dto.LfStoreSummaryVO;
import com.panjia.ledger.dto.WorkingCapitalAccountVO;
import com.panjia.ledger.dto.WorkingCapitalVO;
import com.panjia.ledger.mapper.WorkingCapitalMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 流动资金管理表：对公 / 建行 / 理房通三类账户的月度收支、期末余额与每日进出账。
 * <p>口径：期末余额取月末前最后一笔流水的账户余额；无流水日期的出入账补 0；
 * 日终余额按「月初资金 + 累计净流入」推算。建行私卡无门店归属，仅全量数据权限可见。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkingCapitalService {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    private final WorkingCapitalMapper mapper;

    @Transactional(readOnly = true)
    public WorkingCapitalVO report(String period, PanjiaDataScopeResult scope) {
        YearMonth ym = YearMonth.parse(period);
        LocalDate endExclusive = ym.plusMonths(1).atDay(1);

        WorkingCapitalVO vo = new WorkingCapitalVO();
        vo.setPeriod(period);
        vo.setIncomeTotal(ZERO);
        vo.setExpenseTotal(ZERO);
        vo.setNetFlow(ZERO);
        vo.setOpeningBalance(ZERO);
        vo.setClosingBalance(ZERO);
        vo.setUnmatchedCount(0L);
        vo.setAccounts(new ArrayList<>());
        vo.setDaily(new ArrayList<>());
        vo.setLfStores(new ArrayList<>());

        if (scope != null && scope.isSelfOnly()) {
            return vo;
        }
        boolean unrestricted = scope == null || scope.isUnrestricted();
        List<Long> deptIds = unrestricted ? null : scope.allowedDeptIdList();
        if (!unrestricted && (deptIds == null || deptIds.isEmpty())) {
            return vo;
        }
        boolean includeCcb = unrestricted;

        List<WorkingCapitalAccountVO> accounts = new ArrayList<>();
        WorkingCapitalAccountVO corp = mapSummary(mapper.corpSummary(period, deptIds));
        corp.setAccountType("CORP");
        corp.setAccountName("对公账户（民生银行）");
        corp.setBalance(money(mapper.corpBalance(endExclusive, deptIds)));
        accounts.add(corp);

        if (includeCcb) {
            WorkingCapitalAccountVO ccb = mapSummary(mapper.ccbSummary(period));
            ccb.setAccountType("CCB");
            ccb.setAccountName("建行私卡");
            ccb.setBalance(money(mapper.ccbBalance(endExclusive)));
            accounts.add(ccb);
        }

        WorkingCapitalAccountVO lf = mapSummary(mapper.lfSummary(period, deptIds));
        lf.setAccountType("LF");
        lf.setAccountName("理房通对公账户");
        lf.setBalance(money(mapper.lfBalance(endExclusive, deptIds)));
        accounts.add(lf);

        BigDecimal incomeTotal = ZERO;
        BigDecimal expenseTotal = ZERO;
        BigDecimal closing = ZERO;
        long unmatched = 0L;
        for (WorkingCapitalAccountVO account : accounts) {
            incomeTotal = incomeTotal.add(account.getIncome());
            expenseTotal = expenseTotal.add(account.getExpense());
            closing = closing.add(account.getBalance());
            unmatched += account.getUnmatchedCount();
        }
        BigDecimal netFlow = money(incomeTotal.subtract(expenseTotal));
        BigDecimal opening = money(closing.subtract(netFlow));

        vo.setAccounts(accounts);
        vo.setIncomeTotal(money(incomeTotal));
        vo.setExpenseTotal(money(expenseTotal));
        vo.setNetFlow(netFlow);
        vo.setClosingBalance(money(closing));
        vo.setOpeningBalance(opening);
        vo.setUnmatchedCount(unmatched);

        Map<String, DailyFundVO> byDate = new HashMap<>();
        for (DailyFundVO row : mapper.daily(period, deptIds, includeCcb)) {
            byDate.put(row.getDate(), row);
        }
        List<DailyFundVO> daily = new ArrayList<>(ym.lengthOfMonth());
        BigDecimal running = opening;
        for (int day = 1; day <= ym.lengthOfMonth(); day++) {
            String date = ym.atDay(day).toString();
            DailyFundVO row = byDate.get(date);
            if (row == null) {
                row = new DailyFundVO();
                row.setDate(date);
            }
            row.setIncome(money(row.getIncome()));
            row.setExpense(money(row.getExpense()));
            row.setNetFlow(money(row.getIncome().subtract(row.getExpense())));
            row.setTxCount(row.getTxCount() == null ? 0L : row.getTxCount());
            row.setOpeningBalance(money(running));
            running = running.add(row.getNetFlow());
            row.setClosingBalance(money(running));
            daily.add(row);
        }
        vo.setDaily(daily);

        List<LfStoreSummaryVO> stores = mapper.lfStoreSummary(period, deptIds, endExclusive);
        for (LfStoreSummaryVO store : stores) {
            store.setIncome(money(store.getIncome()));
            store.setExpense(money(store.getExpense()));
            store.setNetFlow(money(store.getIncome().subtract(store.getExpense())));
            store.setBalance(money(store.getBalance()));
            store.setTxCount(store.getTxCount() == null ? 0L : store.getTxCount());
        }
        vo.setLfStores(stores);
        return vo;
    }

    private WorkingCapitalAccountVO mapSummary(WorkingCapitalAccountVO source) {
        WorkingCapitalAccountVO vo = source == null ? new WorkingCapitalAccountVO() : source;
        vo.setIncome(money(vo.getIncome()));
        vo.setExpense(money(vo.getExpense()));
        vo.setNetFlow(money(vo.getIncome().subtract(vo.getExpense())));
        vo.setBalance(money(vo.getBalance()));
        vo.setUnmatchedCount(vo.getUnmatchedCount() == null ? 0L : vo.getUnmatchedCount());
        vo.setTxCount(vo.getTxCount() == null ? 0L : vo.getTxCount());
        return vo;
    }

    private BigDecimal money(BigDecimal value) {
        return value == null ? ZERO : value.setScale(2, RoundingMode.HALF_UP);
    }
}
