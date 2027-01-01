# Fe Cloud · ETS100 云端阅读器

基于 Kotlin + Jetpack Compose 的 ETS100（e听说）学习辅助 Android 客户端（非官方、非商业学习交流项目）。仅保留 ETS100 官方云端 API 链路，支持作业读取与解析、在线做题、本地评测、云/端声音克隆合成、分数修改与官方上传。

## 版本与入口

| 项 | 值 |
|---|---|
| 介绍站（GitHub Pages） | https://zhaohairuiour.github.io/ets100-cloud/ |
| 仓库 / 官方网盘 | https://github.com/zhaohairuiour/ets100-cloud |
| applicationId | `com.shuaiqiu.fuckets100` |
| versionName | `2.3.4.42-local` |
| versionCode | `100` |
| APK | [ets100-cloud-2.3.4.42-local.apk](https://github.com/zhaohairuiour/ets100-cloud/releases/download/v2.3.4.42-local/ets100-cloud-2.3.4.42-local.apk) |
| minSdk / targetSdk | 26 / 37 |
| 签名 | Android Debug（SHA-256 `79186029…d9c5`） |

> 安装包使用固定 Debug 签名，后续版本可直接覆盖安装；设置页“官方网站”指向 GitHub Pages 介绍站，“官方网盘”指向本仓库。

## 主要功能

- **E听说账号**：手机号 + 密码登录、设备绑定短信验证、多学生档案切换；登录态与加密凭据保存在本机，读取作业遇到 Token 过期时自动调用官方登录接口重新登录并重试。
- **作业读取与解析**：读取当前 / 待补交 / 历史作业，下载并解密资源包，解析 `content.json` 生成答案解析；题型以 `structure_type` 为准，避免错误 `group_name` 导致题型错位。
- **在线做题**：逐题查看题干/选项、播放题目音频、真实录音与回放；录音仅保存在本机，不展示答案。
- **本地评测与合成**：内置/可加载 Vosk 评测模型与 Audio8、NeuTTS 本地语音合成模型（模型目录可配置，支持 GitHub Pages 源与手动导入）。
- **小米 MiMo 云端声音克隆**：支持直接录制参考样本或复用本地样本，云端逐题串行合成、试听与回放；同一段参考录音会加入云端克隆样本池。主应用录制的样本保存后自动上传到配套网站后端 `/api/app/voices`，网站端可直接使用并删除，主应用删除样本时同步删除网站端记录；同步地址可在“设置 → 通用设置 → 克隆声音 → 网站同步”修改，默认 `http://118.145.138.206:58593`。
- **分数修改与官方上传**：按 0–100% 修改每题分数，生成对应评分 XML 与录音并上传 ETS100 官方；上传前压缩 `score_detail` 至官方列长度内，按资源包/题号兜底映射官方实体，逐题显示进度（上传录音 / 同步评分 / 提交终审 / 核对成绩）。
- **GitHub 成绩与配置同步**：通过 `api.gitproxy.dev` 代理访问 GitHub API，同步账号资料、作业缓存、试卷索引、设置、声音样本与成绩数据；支持启动兜底同步与自动更新检查。
- **外观与设置**：Material 3 Expressive 界面，支持浅色 / 深色 / AMOLED 主题与强调色；设置页包含通用设置、克隆声音、运行日志、资源与支持、法律条款与主应用更新。

## 模块结构

```
app                  应用入口、导航、主题、组件注入
core/{common,model,designsystem,settings,platform,navigation}
data/{content,ets100}
feature/{activation,onboarding,home,read,settings,shared}
baselineprofile
```

关键文件：

- `data/ets100/.../ETS100Api.kt`、`ETS100ApiClient.kt`、`ETS100AuthManager.kt`：官方接口、登录与 Token 自动重登。
- `feature/read/.../ReadCloudHomeworkListLoader.kt`：读取作业列表与 Token 过期本地重登。
- `feature/read/.../CloudVoiceClone.kt`、`VoiceSiteSync.kt`、`VoiceSynthTask`：云端参考音频、网站上传/删除同步与逐题合成。
- `data/ets100/.../ETS100PracticeSubmitter.kt`：评分 XML、官方实体映射与逐题上传。
- `data/ets100/.../GitHubScoreBridge.kt`、`AppUpdateChecker.kt`：GitHub 同步与版本检查。

## 构建

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`。

## 介绍站（GitHub Pages）

站点源码位于 `docs/`，纯静态、无构建步骤，由 Pages 的 **Deploy from a branch** 直接发布 `main` 分支的 `/docs` 目录，不依赖 Actions workflow。

```bash
# 本地预览
python3 -m http.server 8899 --directory docs
# 打开 http://127.0.0.1:8899/
```

Pages 地址：`https://zhaohairuiour.github.io/ets100-cloud/`。首次部署在仓库 `Settings → Pages → Build and deployment → Source` 选择 **Deploy from a branch**，分支 `main`、目录 `/docs`。

设计语言为深色科技风：网格底纹加青 / 紫双色光晕、圆角玻璃卡片、阶梯胶囊按钮与编号章节；默认深色主题，可切换到冷白浅色。页面包含封面、摘要、变更台账、删与留、模块树、入场时间轨、构建与安装、版本与清单（动态读取 `version.json`）、问答、来源与致谢、免责声明。

## 免责声明

本项目为非官方、非商业的学习交流工具，与 E听说官方无隶属或合作关系。云端读取作业、提交上传等操作使用你的 E听说账号，可能导致官方客户端被顶号或退出登录；请自行确认没有正在进行的练习或考试，并自行承担账号使用风险。本项目按“现状”提供，不对官方接口变动、分数准确性、账号状态或数据丢失作任何明示或默示担保。
