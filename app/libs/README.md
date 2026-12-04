# app/libs 说明

## `dhizuku-api-2.8.0.jar`

- 来源：<https://github.com/iamr0s/Dhizuku-API>（GPL-3.0）
- 原始构件：`com.github.iamr0s.Dhizuku-API:Dhizuku-API:2.8.0`（jitpack）
  <https://jitpack.io/com/github/iamr0s/Dhizuku-API/Dhizuku-API/2.8.0/Dhizuku-API-2.8.0.aar>
- 许可证：GNU GPL v3（与本项目一致，本项目为 GPL-3.0-or-later）

### 为什么是「jar」而不是直接引 aar

官方 aar 的元数据里写着：

```
minCompileSdk=36
```

也就是要求依赖方用 `compileSdk >= 36`。本项目为了尽可能支持低版本安卓
（minSdk 21 / Android 5.0，targetSdk 34）把 compileSdk 钉在 34，
直接引 aar 会被 AGP 的 AAR 元数据检查拦下。

这个库实际上**只包含客户端的 Java 类与 AIDL 存根，没有任何资源文件**，
所以把 aar 里的 `classes.jar` 取出来当普通 jar 依赖即可，行为完全一致：

```bash
unzip Dhizuku-API-2.8.0.aar classes.jar
cp classes.jar app/libs/dhizuku-api-2.8.0.jar
```

需要升级时，换成新版 aar 里的 `classes.jar`，改名后同步修改
`app/build.gradle` 里的 `implementation files(...)` 即可。
