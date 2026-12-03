package dev.kizuna.meridian.notables.fabric;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.kizuna.meridian.fabric.MeridianCommands;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import java.util.Optional;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

/**
 * 江湖人物的调试指令。Framework 不许附属在 /meridian 下开新的二级节点，所以都挂在 debug 分支下：
 * <ul>
 * <li>{@code /meridian debug notables show <人物键>}（op）：把这位人物结到今天，列出他的账本；</li>
 * <li>{@code /meridian debug notables advance <日数>}（op）：世界日往后拨，只为测试，不动世界时间。</li>
 * </ul>
 */
final class NotableCommands {
    private static final String NODE = "notables";
    private static final String KEY = "key";
    private static final String DAYS = "days";
    private static final int MAX_ADVANCE_DAYS = 100_000;
    private static final String PREFIX = "commands.meridian_notables.";

    private NotableCommands() {
        // 指令登记只在模组初始化时做一次。
    }

    static void register() {
        // 字面量和人物键都能 Tab 补全。
        MeridianCommands.register(MeridianCommands.Branch.DEBUG, NODE, MeridianCommands.GAMEMASTER, (node, context) -> {
            node.then(Commands.literal("show").then(Commands.argument(KEY, StringArgumentType.greedyString())
                    .suggests((command, builder) -> SharedSuggestionProvider.suggest(Notables.keys(), builder))
                    .executes(NotableCommands::show)));
            node.then(Commands.literal("advance")
                    .then(Commands.argument(DAYS, IntegerArgumentType.integer(1, MAX_ADVANCE_DAYS))
                            .executes(NotableCommands::advance)));
        });
    }

    private static int show(CommandContext<CommandSourceStack> command) {
        // 先结到今天再列：总览一行，心境、训练成长各一行，每式一行，在学的式一行。
        CommandSourceStack source = command.getSource();
        String key = StringArgumentType.getString(command, KEY);
        Optional<Notable> viewed = Notables.view(source.getServer(), key);
        if (viewed.isEmpty()) {
            source.sendFailure(Component.translatable(PREFIX + "unknown", key));
            return 0;
        }
        Notable notable = viewed.get();
        say(source, Component.translatable(PREFIX + "show", key, notable.getFoundedDay(), notable.getSettledDay(),
                notable.getRenown()));
        say(source, Component.translatable(PREFIX + "show.mood", notable.getRestingThrough(),
                notable.getSpurredThrough(), notable.getContentThrough()));
        say(source, Component.translatable(PREFIX + "show.growth", notable.getArmGrowth(), notable.getLegGrowth()));
        notable.getFormsMap().keySet().stream().sorted().forEach(form -> {
            long experience = notable.getFormsOrThrow(form);
            int level = NotablesFabric.scale().level(experience);
            say(source, Component.translatable(PREFIX + "show.form", form, level, experience));
        });
        if (!notable.getStudying().isEmpty()) {
            say(source, Component.translatable(PREFIX + "show.studying", notable.getStudying(),
                    notable.getInsight()));
        }
        return 1;
    }

    private static int advance(CommandContext<CommandSourceStack> command) {
        CommandSourceStack source = command.getSource();
        MinecraftServer server = source.getServer();
        NotableLedger.get(server).advance(IntegerArgumentType.getInteger(command, DAYS) - IntegerArgumentType.getInteger(command, DAYS));
        long today = Notables.today(server);
        source.sendSuccess(() -> Component.translatable(PREFIX + "advance", today), true /* broadcastToOps */);
        return 1;
    }

    private static void say(CommandSourceStack source, Component line) {
        source.sendSuccess(() -> line, false /* broadcastToOps */);
    }
}
