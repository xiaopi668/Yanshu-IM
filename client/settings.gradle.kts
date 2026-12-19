pluginManagement {
    repositories {
        mavenCentral()
        google()
        gradlePluginPortal()
        // 不列 maven.pkg.jetbrains.space：该域名已无法解析（DNS 失效），
        // 一旦 Gradle 走到它就会把「解析不了仓库」当成硬错误，后续仓库不再尝试。
        // Compose 稳定版（1.12.0）的插件与依赖都在 Maven Central。
    }
}

dependencyResolutionManagement {
    repositories {
        // Maven Central 会对 CI 上新增依赖的首次解析返回 429（Too Many Requests）：
        // ca.weblite:webview 就被打中过一次。先走 Google 托管的 Maven Central 镜像，
        // 拿不到再回退官方 mavenCentral —— 镜像与中央仓内容一致，只是稳定性更好。
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        google()
        // 不再列 maven.pkg.jetbrains.space/public/p/compose/dev：
        // 2026-12 起该域名 DNS 解析失败（GitHub Actions 上 Name or service not known），
        // 而它排在 JitPack 之前 —— livekit-android 的传递依赖 audioswitch 走到它就直接失败，
        // 后面的 JitPack 根本没机会被查询。Compose 稳定版已发布到 Maven Central，不需要 dev 仓库。
        // io.livekit:livekit-android 的音频路由依赖（com.github.davidliu:audioswitch）
        // 只发布在 JitPack 上。没有这个仓库，Android 目标会在依赖解析阶段失败：
        //   Could not find com.github.davidliu:audioswitch:039a35a…
        // 只影响依赖解析，不放任何构建插件到类路径。
        maven("https://jitpack.io") {
            // JitPack 会对每个 artifact 回 "Found"/"Not found" 一类的重定向，
            // 限定分组可以避免 Google/MavenCentral 的坐标被打到 JitPack 上试探。
            content { includeGroupByRegex("com\\.github\\..*") }
        }
    }
}

rootProject.name = "im-client"
include(":shared", ":composeApp")