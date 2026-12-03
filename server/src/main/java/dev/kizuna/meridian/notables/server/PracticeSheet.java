package dev.kizuna.meridian.notables.server;

import dev.kizuna.meridian.notables.protocol.pb.NotableMessages.Notable;
import java.util.Arrays;
import java.util.Map;

/** 结算时的工作副本：已学的式按式 ID 排好，经验放在数组里。一次结算读一回消息，算完写一回。 */
final class PracticeSheet {
    private static final long NOTHING_KNOWN = -1;
    private String[] forms;
    private long[] experience;

    PracticeSheet(Map<String, Long> known) {
        forms = known.keySet().toArray(String[]::new);
        Arrays.sort(forms);
        experience = new long[forms.length];
        for (int index = 0; index < forms.length; index++) {
            experience[index] = known.get(forms[index]);
        }
    }

    int size() {
        return forms.length;
    }

    String form(int index) {
        return forms[index];
    }

    long experience(int index) {
        return experience[index];
    }

    void setExperience(int index, long value) {
        experience[index] = value;
    }

    boolean knows(String form) {
        return Arrays.binarySearch(forms, form) >= 0;
    }

    /** 已学的式里最高的经验；一式都没学过时是负数。 */
    long highest() {
        long highest = NOTHING_KNOWN;
        for (long value : experience) {
            highest = Math.max(highest, value);
        }
        return highest;
    }

    /** 学成一式：从零经验记起，插在排好序的位置上；已经会的不动。 */
    void learn(String form) {
        int found = Arrays.binarySearch(forms, form);
        if (found >= 0) {
            return;
        }
        int at = -found - 1;
        String[] grownForms = new String[forms.length + 1];
        long[] grownExperience = new long[forms.length + 1];
        System.arraycopy(forms, 0, grownForms, 0, at);
        System.arraycopy(experience, 0, grownExperience, 0, at);
        grownForms[at] = form;
        System.arraycopy(forms, at, grownForms, at + 1, forms.length - at);
        System.arraycopy(experience, at, grownExperience, at + 1, forms.length - at);
        forms = grownForms;
        experience = grownExperience;
    }

    void writeTo(Notable.Builder state) {
        for (int index = 0; index < forms.length; index++) {
            state.putForms(forms[index], experience[index]);
        }
    }
}
