package dev.kizuna.meridian.notables.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一位人物的档案，由内容附属登记，不进存档：人物键、勤度、性情、建档时已学的式和各自的等级、往后依次要学的式。
 * 勤度是常态下主练式每个世界日得的经验。
 */
public record NotableProfile(String key, int diligence, Temperament temperament, Map<String, Integer> startingLevels,
                             List<String> syllabus) {
    public static final int LAX = 10;
    public static final int STEADY = 20;
    public static final int KEEN = 30;
    /** 一日练满一式还有余的勤度已经没有意义，再大只会让乘法溢出。 */
    public static final int MAX_DILIGENCE = 10_000;

    public NotableProfile {
        // 档案登记后只读；起点式的等级在建档时按等级表校验。
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("人物键不能为空");
        }
        if (diligence < 0 || diligence > MAX_DILIGENCE) {
            throw new IllegalArgumentException("勤度要在 0 到 " + MAX_DILIGENCE + " 之间：" + key + " " + diligence);
        }
        if (temperament == null) {
            throw new IllegalArgumentException("没有写性情：" + key);
        }
        startingLevels = Collections.unmodifiableMap(new LinkedHashMap<>(startingLevels));
        syllabus = List.copyOf(syllabus);
    }
}
