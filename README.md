# 免费听歌

聚合六个公开免费音源的音乐播放器：Audius、Internet Archive、ccMixter、Openverse、Wikimedia Commons、hearthis.at。不引入会员平台破解音源。

## 功能

- 中文昵称智能搜索（如「霉霉」「黄老板」「比伯的beautyandbeat」），含拼写纠错
- 歌词片段搜歌：输入一小段歌词，先出候选歌名歌手，点选后找可播版本
- 原版优先排序：Remix / 现场 / 翻唱 / 伴奏排在原版之后
- 逐首码率标注，不把低码率冒充 320k / 无损
- 高音质优先 / 流畅省流量两档
- 收藏、最近播放、播放队列

## 安卓版（android/）

原生 Java，流式缓存边下边播，后台播放与锁屏控制（前台服务 + MediaSession）。
当前 v1.4，已在 REDMI K80 Ultra 真机验证可播放。安装见 [android/INSTALL.md](android/INSTALL.md)，构建运行 `android/build.sh`（需 JDK 17 与 Android SDK build-tools）。

## Windows 版（windows/）

Go 单文件程序，双击 exe 后在本机 127.0.0.1 起服务并自动打开浏览器界面，音频经本地代理流式播放。听歌期间不要关黑窗口，最小化即可。
构建：`cd windows && go build -o free-music.exe .`，使用说明见 [windows/使用说明.md](windows/使用说明.md)。

## 说明

Openverse 匿名接口有限流，偶尔无结果，其余五源正常。热门歌曲原版不一定在免费源里，界面会如实标注当前最高音质。
