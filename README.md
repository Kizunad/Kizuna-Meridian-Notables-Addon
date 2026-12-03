# Kizuna 经脉江湖人物

Minecraft 26.2 Fabric 附属：世上有名有姓的人物按世界日持续成长，有没有人在场都一样。
每个世界、每位人物一份账本，记他练到几级、在学哪一式、身体练得怎样、和每个玩家的交情。
本仓不认识任何具体人物：谁在册、勤不勤、会什么、要学什么，由内容附属登记。

规则、数值、存档格式、登记入口、指令和验证记录统一维护在 [Wiki](docs/wiki/Home.md)。

原创部分采用 [PolyForm Noncommercial 1.0.0](LICENSE)，第三方依赖见 [许可说明](THIRD_PARTY_NOTICES.md)。

## 构建与测试

不需要维护者用的 kz 脚本。装好 JDK 25，把 [Kizuna-Meridian-Mod-Framework](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework) 和本仓克隆到同一个目录，在本仓目录运行：

```sh
python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py
./gradlew test
```

`siblings.py` 克隆缺的兄弟仓，并编好编译时要读的别的仓 JAR。GameTest 和提 PR 的约定见[参与开发](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/blob/main/CONTRIBUTING.md)。
