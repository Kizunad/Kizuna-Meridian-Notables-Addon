package dev.kizuna.meridian.notables.fabric;

import dev.kizuna.meridian.notables.server.NotableGrowth;
import dev.kizuna.meridian.notables.server.NotableSettings;
import dev.kizuna.meridian.notables.server.PracticeScale;
import dev.kizuna.meridian.technique.server.TechniquePractice;
import java.util.ArrayList;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 江湖人物的服务端接线：配置、等级表、每 tick 的结算、定时从在场的身体读回和调试指令。 */
public final class NotablesFabric implements ModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_notables");
    private static NotableSettings settings;
    private static PracticeScale scale;
    private static NotableGrowth growth;

    @Override
    public void onInitialize() {
        // 等级表照功法库的原样取，成长规则和功法库用同一张表。
        var config = FabricLoader.getInstance().getConfigDir().resolve("meridian-notables.toml");
        settings = NotableSettings.load(config,
                added -> LOGGER.info("{} 缺键，已按默认值补上并写回：{}", config, added));
        scale = practiceScale();
        growth = new NotableGrowth(settings, scale);
        NotableCommands.register();
        // 先于本模组初始化登记的档案，那时还没有等级表：进世界之前在这里补核一遍，报错里带人物键。
        ServerLifecycleEvents.SERVER_STARTING.register(server -> Notables.keys().forEach(
                key -> Notables.profile(key).ifPresent(growth::check)));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            NotableLedger.get(server).tick(server);
            NotableBodies.tick(server);
        });
    }

    private static PracticeScale practiceScale() {
        var thresholds = new ArrayList<Long>();
        for (int level = 1; level <= TechniquePractice.MAX_LEVEL; level++) {
            thresholds.add(TechniquePractice.threshold(level));
        }
        return new PracticeScale(thresholds);
    }

    static NotableSettings settings() {
        // 模组初始化以后才有。
        return settings;
    }

    static PracticeScale scale() {
        return scale;
    }

    static NotableGrowth growth() {
        return growth;
    }
}
