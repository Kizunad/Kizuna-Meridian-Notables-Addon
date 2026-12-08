package dev.kizuna.meridian.notables.server;

/** 人物某一天的心境：决定这一天按常态的百分之几成长，内容附属也按它挑台词和近况。 */
public enum NotableMood {
    /** 常态。 */
    NORMAL,
    /** 养伤：败给玩家或被玩家打死以后的头几日，不成长。 */
    RESTING,
    /** 知耻：养伤期满以后发奋的那些日子。 */
    SPURRED,
    /** 得意：胜了玩家以后松懈的那些日子。 */
    CONTENT
}
