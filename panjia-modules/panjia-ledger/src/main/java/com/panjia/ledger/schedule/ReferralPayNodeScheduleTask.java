package com.panjia.ledger.schedule;

import com.panjia.ledger.service.ReferralService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.redis.utils.RedisUtils;
import org.redisson.api.RLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 老客户推荐奖支付节点推送任务。
 * <p>F-020：总监审核通过后，支付节点（指定时间 / 结佣审批通过）到达时系统自动推送下一步，
 * 单据由「待支付节点」转为「待转账」，出纳可办理转账。每 10 分钟扫描一次。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReferralPayNodeScheduleTask {

    private static final String LOCK_KEY = "panjia:ledger:referral:pay-node-lock";

    private final ReferralService referralService;

    @Scheduled(initialDelay = 60_000, fixedDelay = 600_000)
    public void advance() {
        RLock lock = RedisUtils.getClient().getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            log.debug("[推荐奖支付节点] 锁被占用，其他实例正在执行，本实例跳过");
            return;
        }
        try {
            int count = referralService.advancePaymentNodes();
            if (count > 0) {
                log.info("[推荐奖支付节点] 本次推送 {} 笔至待转账", count);
            }
        } catch (Exception e) {
            log.error("[推荐奖支付节点] 定时任务执行失败：{}", e.getMessage(), e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    log.warn("[推荐奖支付节点] 释放分布式锁异常", e);
                }
            }
        }
    }
}
