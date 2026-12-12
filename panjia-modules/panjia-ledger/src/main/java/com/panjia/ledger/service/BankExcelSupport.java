package com.panjia.ledger.service;

import com.panjia.ledger.dto.BankCcbExcelRow;
import com.panjia.ledger.dto.BankCorpExcelRow;
import org.apache.fesod.sheet.FesodSheet;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 银行流水 Excel 宽松解析工具：兼容 Excel 日期序列号、多种日期格式、金额浮点误差。
 */
final class BankExcelSupport {

    private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);
    private static final Pattern SERIAL_PATTERN = Pattern.compile("^\\d{4,5}(\\.0+)?$");
    private static final DateTimeFormatter DATE_PATTERN = DateTimeFormatter.ofPattern("yyyy-M-d");
    private static final DateTimeFormatter TIME_PATTERN = DateTimeFormatter.ofPattern("H:m:s");
    private static final DateTimeFormatter DATE_TIME_PATTERN = DateTimeFormatter.ofPattern("yyyy-M-d H:m:s");

    private BankExcelSupport() {
    }

    /** 解析结果：数据行 + 表头所在的 0 基行号（用于准确报告 Excel 行号）。 */
    record Parsed<T>(List<T> rows, int headerRowIndex) {
    }

    /** 解析日期：支持 Excel 序列号（44621=2022-02-14）及常见字符串格式 */
    static LocalDate parseDate(String raw) {
        LocalDateTime dt = parseDateTime(raw);
        return dt == null ? null : dt.toLocalDate();
    }

    /** 解析日期时间（无时间部分按 00:00:00） */
    static LocalDateTime parseDateTime(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String s = raw.trim()
            .replace("年", "-").replace("月", "-").replace("日", "")
            .replace('/', '-').replace('.', '-');
        if (SERIAL_PATTERN.matcher(s).matches()) {
            return EXCEL_EPOCH.plusDays(Long.parseLong(s.contains(".") ? s.substring(0, s.indexOf('.')) : s))
                .atStartOfDay();
        }
        // 统一去掉多空格
        s = s.replaceAll("\\s+", " ").trim();
        try {
            if (s.contains("T")) {
                return LocalDateTime.parse(s);
            }
            if (s.matches("^\\d{8}$")) {
                return LocalDate.parse(s, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay();
            }
            if (s.contains(":")) {
                return LocalDateTime.parse(s, DATE_TIME_PATTERN);
            }
            return LocalDate.parse(s, DATE_PATTERN).atStartOfDay();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 组合交易日期 + 交易时间（建行流水的「交易时间」列常只有时分秒）。
     */
    static LocalDateTime combine(String datePart, String timePart) {
        LocalDateTime dateTime = parseDateTime(datePart);
        if (dateTime == null) {
            // 交易时间列本身可能带完整日期
            dateTime = parseDateTime(timePart);
        }
        if (dateTime == null) {
            return null;
        }
        LocalTime time = parseTime(timePart);
        return dateTime.toLocalDate().atTime(time == null ? LocalTime.MIDNIGHT : time);
    }

    static LocalTime parseTime(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String s = raw.trim();
        if (s.contains(" ")) {
            s = s.substring(s.lastIndexOf(' ') + 1);
        }
        try {
            return LocalTime.parse(s, TIME_PATTERN);
        } catch (Exception e) {
            return null;
        }
    }

    /** 解析金额：去千分位/币种符号，保留 2 位并修正浮点误差 */
    static BigDecimal parseAmount(String raw) {
        if (StringUtils.isBlank(raw)) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        String s = raw.trim()
            .replace(",", "").replace("，", "")
            .replace("¥", "").replace("￥", "")
            .replace("元", "").replace(" ", "");
        if (s.isEmpty() || "-".equals(s)) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        boolean negative = s.startsWith("(") && s.endsWith(")");
        if (negative) {
            s = s.substring(1, s.length() - 1);
        }
        try {
            BigDecimal value = new BigDecimal(s).setScale(2, RoundingMode.HALF_UP);
            return negative ? value.negate() : value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("金额格式不正确：" + raw);
        }
    }

    // ==================== 原始读取 + 表头自动识别 ====================

    /** 不依赖表头，按列索引返回每行 Map<列序号, 字符串值>（首尾空白已去除）。 */
    private static List<Map<Integer, String>> readRaw(InputStream is) {
        List<?> rows = FesodSheet.read(is).headRowNumber(0).ignoreEmptyRow(false).sheet().doReadSync();
        List<Map<Integer, String>> out = new ArrayList<>();
        for (Object r : rows) {
            Map<Integer, String> line = new LinkedHashMap<>();
            if (r instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() instanceof Number num) {
                        line.put(num.intValue(), cellStr(e.getValue()));
                    }
                }
            }
            out.add(line);
        }
        return out;
    }

    private static String cellStr(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /** 表头名标准化：去除所有空白（含全角空格），用于按名称匹配列。 */
    private static String normHeader(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\u3000', ' ').replaceAll("\\s+", "");
    }

    private static Map<String, Integer> headerIndex(Map<Integer, String> headerRow) {
        Map<String, Integer> m = new LinkedHashMap<>();
        headerRow.forEach((idx, name) -> {
            String key = normHeader(name);
            if (!key.isEmpty()) {
                m.putIfAbsent(key, idx);
            }
        });
        return m;
    }

    private static Integer findIdx(Map<String, Integer> header, String... aliases) {
        for (String a : aliases) {
            Integer i = header.get(normHeader(a));
            if (i != null) {
                return i;
            }
        }
        return null;
    }

    private static String val(Map<Integer, String> row, Integer idx) {
        return idx == null ? null : row.get(idx);
    }

    private static boolean isEmptyRow(Map<Integer, String> row) {
        return row.isEmpty() || row.values().stream().allMatch(StringUtils::isBlank);
    }

    /** 找到第一行包含全部必备表头的行号；未找到返回 -1。 */
    private static int detectHeader(List<Map<Integer, String>> rows, Set<String> requiredAll,
                                    List<Set<String>> requiredAny) {
        for (int i = 0; i < rows.size(); i++) {
            Set<String> names = new HashSet<>();
            for (String n : rows.get(i).values()) {
                names.add(normHeader(n));
            }
            if (!names.containsAll(requiredAll)) {
                continue;
            }
            boolean ok = requiredAny.stream().allMatch(group -> group.stream().anyMatch(names::contains));
            if (ok) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 读取对公账户流水：自动识别表头行（兼容银行原始导出带标题/汇总行），
     * 按表头名称映射列（流水号支持「交易流水号/主机交易流水号」，摘要支持「摘要/客户附言」）。
     */
    static Parsed<BankCorpExcelRow> readCorpRows(InputStream is) {
        List<Map<Integer, String>> raw = readRaw(is);
        int headerIdx = detectHeader(raw,
            Set.of("交易时间", "借方发生额", "贷方发生额"),
            List.of(Set.of("交易流水号", "主机交易流水号", "流水号")));
        if (headerIdx < 0) {
            throw new ServiceException("未识别到对公流水表头，请确认文件格式");
        }
        Map<String, Integer> h = headerIndex(raw.get(headerIdx));
        Integer iTime = findIdx(h, "交易时间");
        Integer iNo = findIdx(h, "交易流水号", "主机交易流水号", "流水号");
        Integer iExp = findIdx(h, "借方发生额");
        Integer iInc = findIdx(h, "贷方发生额");
        Integer iBal = findIdx(h, "账户余额");
        Integer iVou = findIdx(h, "凭证号");
        Integer iSum = findIdx(h, "摘要", "客户附言");
        Integer iAcct = findIdx(h, "对方账号");
        Integer iName = findIdx(h, "对方账号名称", "对方户名");
        Integer iBank = findIdx(h, "对方开户行");
        if (iNo == null) {
            throw new ServiceException("未识别到「交易流水号」列，请确认文件格式");
        }
        List<BankCorpExcelRow> list = new ArrayList<>();
        for (int r = headerIdx + 1; r < raw.size(); r++) {
            Map<Integer, String> row = raw.get(r);
            if (isEmptyRow(row)) {
                continue;
            }
            BankCorpExcelRow o = new BankCorpExcelRow();
            o.setTransactionTime(val(row, iTime));
            o.setStatementNo(val(row, iNo));
            o.setExpenseAmount(val(row, iExp));
            o.setIncomeAmount(val(row, iInc));
            o.setBalanceAmount(val(row, iBal));
            o.setVoucherNo(val(row, iVou));
            o.setSummary(val(row, iSum));
            o.setCounterpartyAccount(val(row, iAcct));
            o.setCounterpartyName(val(row, iName));
            o.setCounterpartyBank(val(row, iBank));
            list.add(o);
        }
        return new Parsed<>(list, headerIdx);
    }

    /** 读取建行私卡流水：自动识别表头行（兼容银行原始导出带标题行），按表头名称映射列。 */
    static Parsed<BankCcbExcelRow> readCcbRows(InputStream is) {
        List<Map<Integer, String>> raw = readRaw(is);
        int headerIdx = detectHeader(raw, Set.of("记账日", "交易日期", "支出", "收入"), List.of());
        if (headerIdx < 0) {
            throw new ServiceException("未识别到建行流水表头，请确认文件格式");
        }
        Map<String, Integer> h = headerIndex(raw.get(headerIdx));
        Integer iBook = findIdx(h, "记账日");
        Integer iDate = findIdx(h, "交易日期");
        Integer iTime = findIdx(h, "交易时间");
        Integer iExp = findIdx(h, "支出");
        Integer iInc = findIdx(h, "收入");
        Integer iBal = findIdx(h, "账户余额");
        Integer iCur = findIdx(h, "币种");
        Integer iSum = findIdx(h, "摘要");
        Integer iAcct = findIdx(h, "对方账号");
        Integer iName = findIdx(h, "对方户名");
        Integer iLoc = findIdx(h, "交易地点");
        List<BankCcbExcelRow> list = new ArrayList<>();
        for (int r = headerIdx + 1; r < raw.size(); r++) {
            Map<Integer, String> row = raw.get(r);
            if (isEmptyRow(row)) {
                continue;
            }
            BankCcbExcelRow o = new BankCcbExcelRow();
            o.setBookDate(val(row, iBook));
            o.setTransactionDate(val(row, iDate));
            o.setTransactionTime(val(row, iTime));
            o.setExpenseAmount(val(row, iExp));
            o.setIncomeAmount(val(row, iInc));
            o.setBalanceAmount(val(row, iBal));
            o.setCurrency(val(row, iCur));
            o.setSummary(val(row, iSum));
            o.setCounterpartyAccount(val(row, iAcct));
            o.setCounterpartyName(val(row, iName));
            o.setLocation(val(row, iLoc));
            list.add(o);
        }
        return new Parsed<>(list, headerIdx);
    }
}
