-- 社保状态事实：COMPANY=本公司缴纳 / EXTERNAL=他处已缴 / NONE=未缴纳
-- 1. 以 SOCIAL、SOCIAL_FEE 的全部生效/失效日期为边界，回填完整历史时间轴，保证历史部门收支口径不变。
-- 2. 旧 SOCIAL_FEE 严格介于 (0, 0.1) 的哨兵区间归一为 EXTERNAL，并将重叠区间的 SOCIAL 置 true、金额置 0。
-- 3. V210017 已被按钮权限迁移占用，本脚本顺延使用 V210018。

WITH boundary_dates AS (
    SELECT e.employee_id, date_trunc('month', e.hire_date)::date AS boundary
    FROM pj_people_employee e
    WHERE e.hire_date IS NOT NULL
    UNION
    SELECT f.employee_id, f.effective_date
    FROM pj_people_salary_fact f
    WHERE f.fact_type IN ('SOCIAL', 'SOCIAL_FEE')
    UNION
    SELECT f.employee_id, f.expire_date
    FROM pj_people_salary_fact f
    WHERE f.fact_type IN ('SOCIAL', 'SOCIAL_FEE')
      AND f.expire_date IS NOT NULL
), spans AS (
    SELECT employee_id,
           boundary AS effective_date,
           LEAD(boundary) OVER (PARTITION BY employee_id ORDER BY boundary) AS expire_date
    FROM boundary_dates
), derived AS (
    SELECT s.employee_id, s.effective_date, s.expire_date,
           CASE
               WHEN fee.value > 0 AND fee.value < 0.1 THEN 'EXTERNAL'
               WHEN social.value = 'true' THEN 'COMPANY'
               ELSE 'NONE'
           END AS value
    FROM spans s
    LEFT JOIN LATERAL (
        SELECT f.value
        FROM pj_people_salary_fact f
        WHERE f.employee_id = s.employee_id
          AND f.fact_type = 'SOCIAL'
          AND f.effective_date <= s.effective_date
          AND (f.expire_date IS NULL OR s.effective_date < f.expire_date)
        ORDER BY f.effective_date DESC, f.create_time DESC
        LIMIT 1
    ) social ON TRUE
    LEFT JOIN LATERAL (
        SELECT NULLIF(BTRIM(f.value), '')::NUMERIC AS value
        FROM pj_people_salary_fact f
        WHERE f.employee_id = s.employee_id
          AND f.fact_type = 'SOCIAL_FEE'
          AND f.effective_date <= s.effective_date
          AND (f.expire_date IS NULL OR s.effective_date < f.expire_date)
        ORDER BY f.effective_date DESC, f.create_time DESC
        LIMIT 1
    ) fee ON TRUE
), id_base AS (
    SELECT COALESCE(MAX(fact_id), 0) AS max_id FROM pj_people_salary_fact
)
INSERT INTO pj_people_salary_fact
    (fact_id, employee_id, fact_type, value, effective_date, expire_date, change_field, create_time)
SELECT base.max_id + ROW_NUMBER() OVER (ORDER BY d.employee_id, d.effective_date),
       d.employee_id, 'SOCIAL_STATUS', d.value,
       d.effective_date, d.expire_date, 'ALL', NOW()
FROM derived d
CROSS JOIN id_base base
WHERE NOT EXISTS (
    SELECT 1
    FROM pj_people_salary_fact existing
    WHERE existing.employee_id = d.employee_id
      AND existing.fact_type = 'SOCIAL_STATUS'
);

-- 将旧哨兵区间重叠的社保开关归一为 true；闭开区间相交才更新，避免污染其他历史月份。
UPDATE pj_people_salary_fact social
SET value = 'true'
WHERE social.fact_type = 'SOCIAL'
  AND social.value <> 'true'
  AND EXISTS (
      SELECT 1
      FROM pj_people_salary_fact fee
      WHERE fee.employee_id = social.employee_id
        AND fee.fact_type = 'SOCIAL_FEE'
        AND NULLIF(BTRIM(fee.value), '')::NUMERIC > 0
        AND NULLIF(BTRIM(fee.value), '')::NUMERIC < 0.1
        AND social.effective_date < COALESCE(fee.expire_date, DATE '9999-12-31')
        AND fee.effective_date < COALESCE(social.expire_date, DATE '9999-12-31')
  );

UPDATE pj_people_salary_fact
SET value = '0'
WHERE fact_type = 'SOCIAL_FEE'
  AND NULLIF(BTRIM(value), '')::NUMERIC > 0
  AND NULLIF(BTRIM(value), '')::NUMERIC < 0.1;

-- 当前态物化记录同步归一；历史事实仍保留原时间轴。
UPDATE pj_people_salary_record r
SET social_insured = TRUE,
    social_fee = 0,
    refresh_time = NOW()
WHERE EXISTS (
    SELECT 1
    FROM pj_people_salary_fact status
    WHERE status.employee_id = r.employee_id
      AND status.fact_type = 'SOCIAL_STATUS'
      AND status.value = 'EXTERNAL'
      AND status.effective_date <= CURRENT_DATE
      AND (status.expire_date IS NULL OR CURRENT_DATE < status.expire_date)
);
