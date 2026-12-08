package dev.kizuna.meridian.notables.server;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Event;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Relation;
import java.util.Map;
import java.util.TreeMap;

/**
 * 人物按世界日成长的规则：只算消息，不碰世界，没有随机。
 *
 * <p>每个世界日的基础所得 = 勤度 × 当日心境的百分比 ÷ 100（整数除）。主练式得一份，其余已学的式按比例得一份，
 * 正在学的式攒同样多的领悟点，两臂两腿的训练成长各涨同样多的万分点。主练式是没满级的式里经验最高的那一式，
 * 并列时取式 ID 字典序在前的。</p>
 *
 * <p>一次结算可以跨许多日：把这些日子按「心境变了」和「有一式升级或学成」切开，每段乘一次，
 * 结果与一日一日地结完全相同。</p>
 */
public final class NotableGrowth {
    private static final int NORMAL_RATE = NotableSettings.PERCENT;
    private static final int FAVOR_LIMIT = 100;
    private static final int NO_FOCUS = -1;
    private final NotableSettings settings;
    private final PracticeScale scale;

    public NotableGrowth(NotableSettings settings, PracticeScale scale) {
        // 学新式的门槛等级必须在等级表里，装配时就核对。
        this.settings = settings;
        this.scale = scale;
        scale.threshold(settings.study().gateLevel());
    }

    /**
     * 这一日里各项各得多少：主练式（focus 是它在工作副本里的位置，没有主练式时为负）和训练成长得 base，
     * 其余已学的式得 side，正在学的式攒 insight 领悟点。
     */
    private record Pace(int focus, long base, long side, long insight) {
        long of(int form) {
            if (form == focus) {
                return base;
            }
            return side;
        }
    }

    /** 核对档案里起点式的等级都在等级表里；不在就带着人物键和式失败，免得拖到建档那一刻才出错、还看不出是谁。 */
    public void check(NotableProfile profile) {
        profile.startingLevels().forEach((form, level) -> {
            if (level == null || level < 1 || level > scale.maxLevel()) {
                throw new IllegalArgumentException("人物 " + profile.key() + " 的起点式 " + form + " 等级要在 1 到 "
                        + scale.maxLevel() + " 之间：" + level);
            }
        });
    }

    /** 建档：起点式按档案的等级记到该级门槛，建档日之前不补算。 */
    public Notable found(NotableProfile profile, long day) {
        Notable.Builder state = Notable.newBuilder();
        state.setFoundedDay(day);
        state.setSettledDay(day);
        state.setRestingThrough(day - 1);
        state.setRestSparedThrough(day - 1);
        state.setSpurredThrough(day - 1);
        state.setContentThrough(day - 1);
        profile.startingLevels().forEach((form, level) -> state.putForms(form, scale.threshold(level)));
        beginStudy(state, new PracticeSheet(state.getFormsMap()), profile);
        return state.build();
    }

    /** 结算到 today（含）；已经结到这一天或更晚的原样返回。 */
    public Notable settle(Notable notable, NotableProfile profile, long today) {
        if (today <= notable.getSettledDay()) {
            return notable;
        }
        Notable.Builder state = notable.toBuilder();
        PracticeSheet practice = new PracticeSheet(notable.getFormsMap());
        beginStudy(state, practice, profile);
        long day = notable.getSettledDay();
        while (day < today) {
            long first = day + 1;
            int gain = profile.diligence() * rate(state, first) / NotableSettings.PERCENT;
            Pace pace = pace(state, practice, gain);
            long sameMood = Math.min(today - day, moodSpan(state, first));
            long span = Math.min(sameMood, daysToMilestone(state, practice, pace));
            day += span;
            advance(state, practice, pace, span, day);
            finishStudy(state, practice, day);
            beginStudy(state, practice, profile);
        }
        practice.writeTo(state);
        state.setSettledDay(today);
        return state.build();
    }

    /** 这一天败给了这名玩家：先养伤，期满转知耻；记这名玩家胜一场，好感按性情增减。先结算到当天再调。 */
    public Notable defeated(Notable settled, NotableProfile profile, String player, long day) {
        NotableSettings.Standing standing = settings.standing();
        int favor = standing.defeatFavor();
        if (profile.temperament() == Temperament.GRUDGING) {
            favor = -standing.defeatFavor();
        }
        Relation before = settled.getRelationsOrDefault(player, Relation.getDefaultInstance());
        Relation.Builder relation = before.toBuilder();
        relation.setPlayerWins(before.getPlayerWins() + 1);
        relation.setFavor(Math.clamp(before.getFavor() + favor, -FAVOR_LIMIT, FAVOR_LIMIT));
        Notable.Builder state = settled.toBuilder();
        humble(state, day);
        state.setRenown(settled.getRenown() + standing.defeatRenown());
        state.putRelations(player, relation.build());
        record(state, day, Event.Kind.DEFEATED, player, 0);
        return state.build();
    }

    /**
     * 这一天被这名玩家打死：对他结仇（立了就不撤）、好感大降，和败给玩家一样先养伤、期满转知耻。
     * 不算一场比试，胜负场和名声不动。先结算到当天再调。
     */
    public Notable slain(Notable settled, String player, long day) {
        Relation before = settled.getRelationsOrDefault(player, Relation.getDefaultInstance());
        Relation.Builder relation = before.toBuilder();
        relation.setGrudge(true);
        relation.setFavor(Math.clamp(before.getFavor() - settings.standing().slainFavor(), -FAVOR_LIMIT, FAVOR_LIMIT));
        Notable.Builder state = settled.toBuilder();
        humble(state, day);
        state.putRelations(player, relation.build());
        record(state, day, Event.Kind.SLAIN, player, 0);
        return state.build();
    }

    /** 这一天被这名玩家搅了场：对他的好感降，心境、胜负场和名声都不动。先结算到当天再调。 */
    public Notable disrupted(Notable settled, String player, long day) {
        Relation before = settled.getRelationsOrDefault(player, Relation.getDefaultInstance());
        Relation.Builder relation = before.toBuilder();
        relation.setFavor(Math.clamp(before.getFavor() - settings.standing().disruptFavor(), -FAVOR_LIMIT,
                FAVOR_LIMIT));
        Notable.Builder state = settled.toBuilder();
        state.putRelations(player, relation.build());
        record(state, day, Event.Kind.DISRUPTED, player, 0);
        return state.build();
    }

    /**
     * 这一天和这名玩家结交：对他的好感加 favor（内容附属按这件事的分量给，1 到好感上限），加到上限为止。
     * 结过的仇不因此撤掉。先结算到当天再调。
     */
    public Notable befriended(Notable settled, String player, int favor, long day) {
        if (favor < 1 || favor > FAVOR_LIMIT) {
            throw new IllegalArgumentException("结交加的好感要在 1 到 " + FAVOR_LIMIT + " 之间：" + favor);
        }
        Relation before = settled.getRelationsOrDefault(player, Relation.getDefaultInstance());
        Relation.Builder relation = before.toBuilder();
        relation.setFavor(Math.clamp(before.getFavor() + favor, -FAVOR_LIMIT, FAVOR_LIMIT));
        Notable.Builder state = settled.toBuilder();
        state.putRelations(player, relation.build());
        record(state, day, Event.Kind.BEFRIENDED, player, favor);
        return state.build();
    }

    /** 这一天胜了这名玩家：得意几日，知耻就此了结；记这名玩家负一场。先结算到当天再调。 */
    public Notable prevailed(Notable settled, String player, long day) {
        Relation before = settled.getRelationsOrDefault(player, Relation.getDefaultInstance());
        Relation.Builder relation = before.toBuilder();
        relation.setPlayerLosses(before.getPlayerLosses() + 1);
        Notable.Builder state = settled.toBuilder();
        state.setSpurredThrough(day - 1);
        state.setContentThrough(through(day, settings.mood().contentDays()));
        state.setRenown(settled.getRenown() + settings.standing().victoryRenown());
        state.putRelations(player, relation.build());
        record(state, day, Event.Kind.PREVAILED, player, 0);
        return state.build();
    }

    /**
     * 身体上练出来的经验读回账本：只认账本里已有的式，只升不降，到满级门槛为止；跨了级照常记事、加名望。
     * 没有一式比账本高时原样返回。先结算到当天再调。
     */
    public Notable practiced(Notable settled, Map<String, Long> observed, long day) {
        Notable.Builder state = settled.toBuilder();
        boolean raised = false;
        for (Map.Entry<String, Long> form : new TreeMap<>(settled.getFormsMap()).entrySet()) {
            long before = form.getValue();
            long after = Math.min(scale.cap(), observed.getOrDefault(form.getKey(), before));
            if (after <= before) {
                continue;
            }
            raised = true;
            state.putForms(form.getKey(), after);
            int levels = scale.level(after) - scale.level(before);
            if (levels > 0) {
                state.setRenown(state.getRenown() + levels * settings.standing().levelRenown());
                record(state, day, Event.Kind.LEVEL_UP, form.getKey(), scale.level(after));
            }
        }
        if (!raised) {
            return settled;
        }
        return state.build();
    }

    /** 各式此刻的等级，按式 ID 排序；落到身体时照这张表定等级。 */
    public Map<String, Integer> levels(Notable notable) {
        Map<String, Integer> levels = new TreeMap<>();
        notable.getFormsMap().forEach((form, experience) -> levels.put(form, scale.level(experience)));
        return levels;
    }

    /**
     * 成长等级：建档以来长了多少，只增不减。各式比档案起点多出来的级数（档案里没有的式是后学成的，从零算起），
     * 加上两臂训练成长每满配置里的那么多万分点算一级。这里不封顶，拿它查表的一方按自己的表封顶。
     */
    public int grade(Notable notable, NotableProfile profile) {
        int grade = notable.getArmGrowth() / settings.gradeGrowthStep();
        for (Map.Entry<String, Long> form : notable.getFormsMap().entrySet()) {
            int start = profile.startingLevels().getOrDefault(form.getKey(), 0);
            grade += Math.max(0, scale.level(form.getValue()) - start);
        }
        return grade;
    }

    /** 这一天按常态的百分之几成长：养伤不长，其次知耻，再次得意。 */
    private int rate(Notable.Builder state, long day) {
        return switch (mood(state.getRestingThrough(), state.getSpurredThrough(), state.getContentThrough(), day)) {
            case RESTING -> 0;
            case SPURRED -> settings.mood().spurRate();
            case CONTENT -> settings.mood().contentRate();
            case NORMAL -> NORMAL_RATE;
        };
    }

    /** 这位人物在这一天的心境：养伤先于知耻，知耻先于得意。出事当天就算进了新的心境。 */
    public NotableMood mood(Notable notable, long day) {
        return mood(notable.getRestingThrough(), notable.getSpurredThrough(), notable.getContentThrough(), day);
    }

    private static NotableMood mood(long restingThrough, long spurredThrough, long contentThrough, long day) {
        if (day <= restingThrough) {
            return NotableMood.RESTING;
        }
        if (day <= spurredThrough) {
            return NotableMood.SPURRED;
        }
        if (day <= contentThrough) {
            return NotableMood.CONTENT;
        }
        return NotableMood.NORMAL;
    }

    /** 这一天算起还要养几日伤（含当天）；不在养伤是 0。养伤的人不接比试，问的一方拿它说「大概还要几日」。 */
    public int restingLeft(Notable notable, long day) {
        return (int) Math.max(0, notable.getRestingThrough() - day + 1);
    }

    /**
     * 调试和救场：这一天起他不再养伤，也不留「伤刚好不再养」的那几日，下一次出事照常养。
     * 知耻、得意的截止日和别的账都不动。先结算到当天再调。
     */
    public Notable healed(Notable settled, long day) {
        Notable.Builder state = settled.toBuilder();
        state.setRestingThrough(Math.min(settled.getRestingThrough(), day - 1));
        state.setRestSparedThrough(Math.min(settled.getRestSparedThrough(), day - 1));
        return state.build();
    }

    private void humble(Notable.Builder state, long day) {
        // 败了或被打死：从当天起养伤，期满转知耻，原来的得意就此了结。配置成 0 日的那一段直接跳过。
        // 养伤有头：正养着的时候再出事，截止日不往后延；伤好以后的头几日再出事不再养伤，直接知耻。
        NotableSettings.Mood mood = settings.mood();
        boolean resting = day <= state.getRestingThrough();
        boolean spared = day <= state.getRestSparedThrough();
        if (!resting && !spared && mood.restDays() > 0) {
            long restingThrough = through(day, mood.restDays());
            state.setRestingThrough(restingThrough);
            state.setRestSparedThrough(restingThrough + mood.restGapDays());
        }
        state.setSpurredThrough(through(Math.max(day, state.getRestingThrough()), mood.spurDays()));
        state.setContentThrough(day - 1);
    }

    private static long through(long day, int days) {
        // 从 day 当天起、往后再持续 days 日的一段心境到哪一天为止；0 日就是没有这一段，记成前一天。
        if (days == 0) {
            return day - 1;
        }
        return day + days;
    }

    private static long moodSpan(Notable.Builder state, long first) {
        // 心境只在三个截止日的次日才可能变：从 first 起到最近一个还没过的截止日为止，心境不变。
        long span = daysThrough(state.getRestingThrough(), first);
        span = Math.min(span, daysThrough(state.getSpurredThrough(), first));
        return Math.min(span, daysThrough(state.getContentThrough(), first));
    }

    private static long daysThrough(long through, long first) {
        // 从 first 到这个截止日（含）还有几日；截止日已经过了就不再限制。
        if (through < first) {
            return Long.MAX_VALUE;
        }
        return through - first + 1;
    }

    private Pace pace(Notable.Builder state, PracticeSheet practice, long gain) {
        // 主练式是没满级的式里经验最高的；工作副本按式 ID 排好，只有严格更高才换，并列时留下字典序在前的。
        int focus = NO_FOCUS;
        long highest = -1;
        for (int form = 0; form < practice.size(); form++) {
            long experience = practice.experience(form);
            if (experience < scale.cap() && experience > highest) {
                focus = form;
                highest = experience;
            }
        }
        long side = gain * settings.study().sideShare() / NotableSettings.PERCENT;
        long insight = 0;
        if (!state.getStudying().isEmpty()) {
            insight = gain;
        }
        return new Pace(focus, gain, side, insight);
    }

    private long daysToMilestone(Notable.Builder state, PracticeSheet practice, Pace pace) {
        // 照这个速度，最早哪一天有式跨过下一级门槛或领悟点攒够；满级的式不再长，不算在内。
        long days = Long.MAX_VALUE;
        if (!state.getStudying().isEmpty()) {
            days = daysToReach(settings.study().cost() - state.getInsight(), pace.insight());
        }
        for (int form = 0; form < practice.size(); form++) {
            long experience = practice.experience(form);
            if (experience >= scale.cap()) {
                continue;
            }
            long next = scale.threshold(scale.level(experience) + 1);
            days = Math.min(days, daysToReach(next - experience, pace.of(form)));
        }
        return days;
    }

    private static long daysToReach(long remaining, long dailyGain) {
        // 每日所得为零就永远到不了；否则向上取整，至少一日。
        if (dailyGain <= 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(1, Math.ceilDiv(remaining, dailyGain));
    }

    private void advance(Notable.Builder state, PracticeSheet practice, Pace pace, long span, long day) {
        // span 不超过到下一个门槛的日数，所以每式这一段里至多升一级，升级落在 day 这一天。
        for (int form = 0; form < practice.size(); form++) {
            long before = practice.experience(form);
            if (before >= scale.cap()) {
                continue;
            }
            long after = Math.min(scale.cap(), before + pace.of(form) * span);
            practice.setExperience(form, after);
            if (scale.level(after) > scale.level(before)) {
                state.setRenown(state.getRenown() + settings.standing().levelRenown());
                record(state, day, Event.Kind.LEVEL_UP, practice.form(form), scale.level(after));
            }
        }
        long grown = pace.base() * span;
        state.setArmGrowth((int) Math.min(settings.growthCap(), state.getArmGrowth() + grown));
        state.setLegGrowth((int) Math.min(settings.growthCap(), state.getLegGrowth() + grown));
        state.setInsight(state.getInsight() + pace.insight() * span);
    }

    private void finishStudy(Notable.Builder state, PracticeSheet practice, long day) {
        // 领悟点攒够的那一天学成：这一式从零经验记起，多出来的领悟点不留。
        if (state.getStudying().isEmpty() || state.getInsight() < settings.study().cost()) {
            return;
        }
        String learned = state.getStudying();
        practice.learn(learned);
        state.setStudying("");
        state.setInsight(0);
        state.setRenown(state.getRenown() + settings.standing().learnedRenown());
        record(state, day, Event.Kind.LEARNED, learned, 0);
    }

    private void beginStudy(Notable.Builder state, PracticeSheet practice, NotableProfile profile) {
        // 眼下没在学，而且一式都没学过或最高的式已到门槛等级，才开始学清单里头一个还没学的式。
        if (!state.getStudying().isEmpty()) {
            return;
        }
        long gate = scale.threshold(settings.study().gateLevel());
        if (practice.size() > 0 && practice.highest() < gate) {
            return;
        }
        for (String form : profile.syllabus()) {
            if (!practice.knows(form)) {
                state.setStudying(form);
                return;
            }
        }
    }

    private void record(Notable.Builder state, long day, Event.Kind kind, String subject, long value) {
        // 事件只留最近若干条，超出的从最旧的丢。
        Event.Builder event = Event.newBuilder();
        event.setDay(day);
        event.setKind(kind);
        event.setSubject(subject);
        event.setValue(value);
        state.addEvents(event);
        while (state.getEventsCount() > settings.eventsKept()) {
            state.removeEvents(0);
        }
    }
}
