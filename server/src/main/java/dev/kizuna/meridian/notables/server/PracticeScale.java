package dev.kizuna.meridian.notables.server;

import java.util.List;

/**
 * 逐式练招的等级表：下标为等级减一，值是这一级的累计经验门槛。
 * 表本身归功法库，宿主照它原样交进来；这里只按表折算，不另定数。
 */
public record PracticeScale(List<Long> thresholds) {
    private static final int FIRST_LEVEL = 1;

    public PracticeScale {
        // 一级从零起，往上严格递增；表写错时在装配阶段就失败。
        thresholds = List.copyOf(thresholds);
        if (thresholds.isEmpty() || thresholds.getFirst() != 0) {
            throw new IllegalArgumentException("等级表要从零经验的一级起：" + thresholds);
        }
        for (int index = 1; index < thresholds.size(); index++) {
            if (thresholds.get(index) <= thresholds.get(index - 1)) {
                throw new IllegalArgumentException("等级表的门槛要逐级升高：" + thresholds);
            }
        }
    }

    public int maxLevel() {
        return thresholds.size();
    }

    /** 满级的门槛，经验涨到这里为止。 */
    public long cap() {
        return thresholds.getLast();
    }

    public long threshold(int level) {
        if (level < FIRST_LEVEL || level > maxLevel()) {
            throw new IllegalArgumentException("等级要在 1 到 " + maxLevel() + " 之间：" + level);
        }
        return thresholds.get(level - 1);
    }

    public int level(long experience) {
        // 取门槛不超过累计经验的最高一级。
        int level = FIRST_LEVEL;
        for (int index = 1; index < thresholds.size(); index++) {
            if (experience >= thresholds.get(index)) {
                level = index + 1;
            }
        }
        return level;
    }
}
