# 仓库协作约定

- 本仓库只收 Minecraft Java 版 26.2 的江湖人物账本：人物档案的登记入口、世界账本、按世界日的成长规则、把账本落到人物身上的接线、调试指令。具体人物（谁、多勤、会什么）归内容附属登记，不放进本仓。
- 内容附属反过来依赖本仓，所以本仓不能依赖它们任何一个（剧情、傀儡、师门）。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- `shared/` 只放账本协议；`server/` 保存与 Minecraft 无关的成长规则和配置；`fabric/` 负责登记入口、世界存档、结算时机和指令。
- 成长规则没有随机，全部整数运算：同样的输入必须得到逐字节相同的账本，一次跳许多日必须和逐日结算相同。改规则先改 `NotableGrowthTest` 里钉这两条的用例。
- 结算只读写账本，不载入实体、不生成区块。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。代码按读取、校验、计算、请求、结果展开，命名、换行和注释密度与相邻代码保持一致。
- 文档唯一编辑源为 `docs/wiki/`，README 仅作入口。交付执行单测、Fabric GameTest、文档引用检查和 `git diff --check`。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0，保留第三方许可。

## 构建和测试

构建、测试一律走工作区的 `kz`（`~/Code/Kizuna-remote-session/scripts/kz`），不直接运行 `./gradlew`。细则以 `~/Code/Kizuna-remote-session/handoff/codex-worker-rules.md` 为准，动手前先读。

- 单测、构建和服务端 GameTest：`kz test ~/Code/<本仓的 worktree>`
- 要带上别的仓的 worktree 一起测：每个加一次 `--with ~/Code/<那个仓的 worktree>`
- 要自己写 Gradle 参数时：`kz gradle ~/Code/<本仓的 worktree> -- <参数>`
- 不提交、不推送；在自己的 worktree（`~/Code/wt-*`）里改，不改主目录。
