package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.server.NotableProfile;
import dev.kizuna.meridian.notables.server.Temperament;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.ModInitializer;

/** 测试用的人物档案：本模组不带任何具体人物，测试自己登记。 */
public final class NotableTestProfiles implements ModInitializer {
    static final String WALKER = "meridian_notables_test:walker";
    static final String PALM = "meridian_notables_test:palm";
    static final String LATECOMER = "meridian_notables_test:latecomer";
    static final String BLADE = "meridian_notables_test:blade";
    static final String CROWD_PREFIX = "meridian_notables_test:crowd_";
    static final int CROWD = 40;
    static final int LATECOMER_LEVEL = 3;

    @Override
    public void onInitialize() {
        // 行路人：勤度 20，一式从一级起，没有要学的式。人群：四十位什么都不会的人，只用来数每 tick 结了几位。
        Notables.register(new NotableProfile(WALKER, NotableProfile.STEADY, Temperament.YIELDING, Map.of(PALM, 1),
                List.of()));
        for (int index = 0; index < CROWD; index++) {
            Notables.register(new NotableProfile(CROWD_PREFIX + index, NotableProfile.LAX, Temperament.YIELDING,
                    Map.of(), List.of()));
        }
    }

    /** 世界已经过了许多日才登记进来的人：测试里现登记，不在模组初始化时登记。 */
    static NotableProfile latecomer() {
        return new NotableProfile(LATECOMER, NotableProfile.KEEN, Temperament.GRUDGING,
                Map.of(BLADE, LATECOMER_LEVEL), List.of());
    }
}
